package dev.ahmershah.chunkkeel.web;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfFilter;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;

@Configuration
public class SecurityConfig {
    @Bean
    BCryptPasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(12); }

    @Bean
    UserDetailsService users(BCryptPasswordEncoder encoder,
                             @Value("${chunkkeel.admin-password}") String admin,
                             @Value("${chunkkeel.client-password}") String client) {
        var accounts = new ArrayList<UserDetails>();
        accounts.add(account(encoder, "operator", admin, "OPERATOR"));
        if (!client.isBlank()) accounts.add(account(encoder, "client", client, "CLIENT"));
        return new InMemoryUserDetailsManager(accounts);
    }

    private UserDetails account(BCryptPasswordEncoder encoder, String username, String password, String role) {
        if (password.length() < 14 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalStateException("Configure a 14–72 byte password for " + username + " using environment variables");
        }
        return User.withUsername(username).password(encoder.encode(password)).roles(role).build();
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http, @Value("${chunkkeel.blocked-addresses:}") String blockedAddresses) throws Exception {
        http.authorizeHttpRequests(auth -> auth
                        .requestMatchers("/", "/docs", "/login", "/assets/**", "/favicon.svg", "/robots.txt",
                                "/sitemap.xml", "/llms.txt", "/llms-full.txt", "/health", "/error").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/download/signed").permitAll()
                        .requestMatchers("/api/nodes/**").hasRole("OPERATOR")
                        .requestMatchers("/console", "/api/**").authenticated()
                        .anyRequest().denyAll())
                .formLogin(form -> form.loginPage("/login").defaultSuccessUrl("/console", true).permitAll())
                .httpBasic(Customizer.withDefaults())
                .logout(logout -> logout.logoutSuccessHandler((request, response, authentication) -> response.sendRedirect("/login?logout"))
                        .invalidateHttpSession(true).deleteCookies("JSESSIONID"))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) -> {
                            String path = request.getServletPath();
                            if (path.equals("/console")) response.sendRedirect("/login");
                            else if (path.startsWith("/api/")) {
                                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                                response.setContentType("application/json");
                                response.getWriter().write("{\"message\":\"Authentication required.\"}");
                            } else browserError(response, 404, "Page not found", "The requested page is unavailable.");
                        })
                        .accessDeniedHandler((request, response, exception) -> {
                            if (request.getServletPath().startsWith("/api/")) {
                                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                                response.setContentType("application/json");
                                response.getWriter().write("{\"message\":\"Access denied or expired security token. Refresh and retry.\"}");
                            } else if (request.getServletPath().equals("/login") || request.getServletPath().equals("/logout")) {
                                browserError(response, 403, "Session expired", "Refresh the sign-in page and try again.");
                            } else browserError(response, 404, "Page not found", "The requested page is unavailable.");
                        }))
                .headers(headers -> headers
                        .frameOptions(frame -> frame.deny())
                        .cacheControl(cache -> cache.disable()))
                .addFilterBefore(new RequestProtectionFilter(Clock.systemUTC(), blockedAddresses), CsrfFilter.class);
        return http.build();
    }

    private static void browserError(HttpServletResponse response, int status, String title, String detail) throws java.io.IOException {
        response.setStatus(status);
        response.setHeader("X-Robots-Tag", "noindex, nofollow");
        response.setHeader("Cache-Control", "no-store");
        response.setContentType("text/html;charset=UTF-8");
        response.getWriter().write("""
                <!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
                <meta name="robots" content="noindex,nofollow"><title>%s — Chunkkeel</title><link rel="icon" href="/favicon.svg"><link rel="stylesheet" href="/assets/site.css"></head>
                <body class="marketing"><header class="public-header shell"><a class="brand" href="/"><img src="/assets/mark.svg" alt="" width="32" height="32"><span>chunkkeel<span class="brand-period">.</span></span></a></header>
                <main class="shell login-layout"><div class="login-intro"><p>%d</p><h1>%s</h1><p>%s</p></div><div class="login-panel"><a class="button primary" href="/">Return home</a><p><a class="text-link" href="/login">Sign in to the console</a></p></div></main></body></html>
                """.formatted(title, status, title, detail));
    }
}
