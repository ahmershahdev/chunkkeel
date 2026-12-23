package dev.ahmershah.chunkkeel.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class RequestProtectionFilter extends OncePerRequestFilter {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final RateLimiter limiter;
    private final List<IpAddressMatcher> blockedAddresses;

    RequestProtectionFilter(Clock clock) { this(clock, ""); }

    RequestProtectionFilter(Clock clock, String blockedAddresses) {
        limiter = new RateLimiter(clock);
        this.blockedAddresses = Arrays.stream(blockedAddresses.split(","))
                .map(String::strip).filter(address -> !address.isEmpty())
                .map(IpAddressMatcher::new).toList();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getServletPath();
        byte[] random = new byte[24];
        RANDOM.nextBytes(random);
        String nonce = Base64.getEncoder().encodeToString(random);
        request.setAttribute("cspNonce", nonce);
        response.setHeader("Content-Security-Policy", "default-src 'none'; script-src 'nonce-" + nonce
                + "' 'strict-dynamic'; style-src 'self'; img-src 'self' data:; font-src 'self'; connect-src 'self'; "
                + "form-action 'self'; base-uri 'none'; frame-ancestors 'none'; object-src 'none'");
        response.setHeader("Referrer-Policy", "strict-origin-when-cross-origin");
        response.setHeader("Permissions-Policy", "camera=(), microphone=(), geolocation=(), payment=()");
        response.setHeader("Cross-Origin-Resource-Policy", "same-origin");
        if (path.startsWith("/assets/") || path.equals("/favicon.svg") || path.equals("/robots.txt")
                || path.equals("/sitemap.xml") || path.equals("/llms.txt") || path.equals("/llms-full.txt")) {
            response.setHeader("Cache-Control", "public, no-cache");
        } else {
            response.setHeader("Cache-Control", "no-store");
        }
        if (path.equals("/console") || path.equals("/login") || path.equals("/health") || path.startsWith("/api/")) {
            response.setHeader("X-Robots-Tag", "noindex, nofollow, noarchive");
        }
        if (blockedAddresses.stream().anyMatch(matcher -> matcher.matches(request))) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("X-Robots-Tag", "noindex, nofollow, noarchive");
            response.setContentType("application/json");
            response.getWriter().write("{\"message\":\"Access denied.\"}");
            return;
        }
        boolean login = path.equals("/login") && "POST".equals(request.getMethod());
        boolean basic = request.getHeader("Authorization") != null;
        boolean api = path.startsWith("/api/");
        boolean mutation = api && !"GET".equals(request.getMethod()) && !"HEAD".equals(request.getMethod());
        if ((login && !limiter.allow("login:" + request.getRemoteAddr(), 8))
                || (basic && !limiter.allow("basic:" + request.getRemoteAddr(), 60))
                || (api && !limiter.allow("api:" + request.getRemoteAddr(), 180))
                || (path.equals("/api/overview") && !limiter.allow("verify:" + request.getRemoteAddr(), 20))
                || (mutation && !limiter.allow("write:" + request.getRemoteAddr(), 30))) {
            response.setStatus(429);
            response.setHeader("Retry-After", "60");
            response.setContentType("application/json");
            response.getWriter().write("{\"message\":\"Too many requests. Try again in one minute.\"}");
            return;
        }
        chain.doFilter(request, response);
    }

    static final class RateLimiter {
        private static final int MAX_KEYS = 10_000;
        private final Clock clock;
        private final Map<String, Window> windows = new HashMap<>();
        private long currentMinute = -1;

        RateLimiter(Clock clock) { this.clock = clock; }

        synchronized boolean allow(String key, int limit) {
            long minute = clock.millis() / 60_000;
            if (minute != currentMinute) {
                windows.clear();
                currentMinute = minute;
            }
            Window window = windows.get(key);
            if (window == null) {
                if (windows.size() >= MAX_KEYS) return false;
                window = new Window();
                windows.put(key, window);
            }
            if (window.count >= limit) return false;
            window.count++;
            return true;
        }

        private static final class Window { int count; }
    }
}
