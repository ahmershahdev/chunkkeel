package dev.ahmershah.chunkkeel.web;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;

class RateLimiterTest {
    @Test
    void configuredAddressBansUseTheActualConnectionAddress() throws Exception {
        var clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
        var filter = new RequestProtectionFilter(clock, " , 203.0.113.0/24, 2001:db8::/32, 192.0.2.9");
        for (String address : java.util.List.of("203.0.113.24", "2001:db8::1234", "192.0.2.9")) {
            var request = new org.springframework.mock.web.MockHttpServletRequest("GET", "/assets/site.css");
            request.setServletPath("/assets/site.css");
            request.setRemoteAddr(address);
            request.addHeader("X-Forwarded-For", "192.0.2.1");
            var response = new org.springframework.mock.web.MockHttpServletResponse();
            filter.doFilter(request, response, (req, res) -> fail("Blocked request reached the application"));
            assertEquals(403, response.getStatus());
            assertEquals("no-store", response.getHeader("Cache-Control"));
            assertTrue(response.getHeader("X-Robots-Tag").contains("noindex"));
        }
        var request = new org.springframework.mock.web.MockHttpServletRequest("GET", "/health");
        request.setServletPath("/health");
        request.setRemoteAddr("192.0.2.1");
        request.addHeader("X-Forwarded-For", "203.0.113.24");
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        var reached = new java.util.concurrent.atomic.AtomicBoolean();
        filter.doFilter(request, response, (req, res) -> reached.set(true));
        assertTrue(reached.get());
        assertEquals(200, response.getStatus());
        assertThrows(IllegalArgumentException.class, () -> new RequestProtectionFilter(clock, "300.1.1.1"));
    }

    @Test
    void rejectsNewRateKeysAtBoundedCapacity() {
        var limiter = new RequestProtectionFilter.RateLimiter(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        for (int i = 0; i < 10_000; i++) assertTrue(limiter.allow("key-" + i, 2));
        assertFalse(limiter.allow("overflow", 2));
        assertTrue(limiter.allow("key-0", 2));
        assertFalse(limiter.allow("key-0", 2));
    }

    @Test
    void everyEndpointBudgetRejectsAbuseWhileHeadRemainsReadOnly() throws Exception {
        for (var scenario : java.util.List.of(new Scenario("/login", "POST", false, 8), new Scenario("/", "GET", true, 60),
                new Scenario("/api/objects", "GET", false, 180), new Scenario("/api/overview", "GET", false, 20),
                new Scenario("/api/objects", "POST", false, 30))) {
            var filter = new RequestProtectionFilter(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
            for (int i = 0; i < scenario.limit; i++) assertEquals(200, invoke(filter, scenario.path, scenario.method, scenario.basic).getStatus());
            var rejected = invoke(filter, scenario.path, scenario.method, scenario.basic);
            assertEquals(429, rejected.getStatus());
            assertEquals("60", rejected.getHeader("Retry-After"));
        }
        var filter = new RequestProtectionFilter(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        for (int i = 0; i < 40; i++) assertEquals(200, invoke(filter, "/api/objects", "HEAD", false).getStatus());
        assertEquals("public, no-cache", invoke(filter, "/favicon.svg", "GET", false).getHeader("Cache-Control"));
        assertEquals("no-store", invoke(filter, "/console", "GET", false).getHeader("Cache-Control"));
    }

    private static org.springframework.mock.web.MockHttpServletResponse invoke(RequestProtectionFilter filter, String path, String method, boolean basic) throws Exception {
        var request = new org.springframework.mock.web.MockHttpServletRequest(method, path);
        request.setServletPath(path);
        if (basic) request.addHeader("Authorization", "Basic fixture");
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> {});
        return response;
    }

    private record Scenario(String path, String method, boolean basic, int limit) {}
    @Test
    void perKeyWindowsResetAndBoundRequests() {
        class MutableClock extends Clock {
            Instant now = Instant.ofEpochSecond(120);
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return now; }
        }
        var clock = new MutableClock();
        var limiter = new RequestProtectionFilter.RateLimiter(clock);
        assertTrue(limiter.allow("login:a", 2));
        assertTrue(limiter.allow("login:a", 2));
        assertFalse(limiter.allow("login:a", 2));
        assertTrue(limiter.allow("login:b", 2));
        clock.now = clock.now.plusSeconds(60);
        assertTrue(limiter.allow("login:a", 2));
    }
}
