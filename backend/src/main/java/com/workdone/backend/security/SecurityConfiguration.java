package com.workdone.backend.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.core.env.Environment;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;

@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

    static final String DISCORD_CALLBACK = "/api/discord/interactions";

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    SecurityFilterChain applicationSecurity(HttpSecurity http, Environment environment,
            @Value("${workdone.security.owner-token:}") String ownerToken) throws Exception {
        if (environment.matchesProfiles("production") && !validOwnerToken(ownerToken)) {
            throw new IllegalStateException("Production requires a valid WORKDONE_OWNER_TOKEN");
        }
        return http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(AbstractHttpConfigurer::disable)
                // Owner requests use an explicit header, Discord uses signed bodies, and health is read-only.
                .csrf(AbstractHttpConfigurer::disable)
                .addFilterAfter(new OwnerTokenFilter(ownerToken), SecurityContextHolderFilter.class)
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(
                                (request, response, cause) -> response.setStatus(HttpServletResponse.SC_UNAUTHORIZED))
                        .accessDeniedHandler(
                                (request, response, cause) -> response.setStatus(HttpServletResponse.SC_FORBIDDEN)))
                .authorizeHttpRequests(routes -> routes
                        .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        .requestMatchers(HttpMethod.HEAD, "/actuator/health").permitAll()
                        .requestMatchers(HttpMethod.POST, DISCORD_CALLBACK).permitAll()
                        .requestMatchers("/api/admin/**", "/api/profile/**", "/actuator/**",
                                "/v3/api-docs", "/v3/api-docs/**", "/v3/api-docs.yaml",
                                "/swagger-ui.html", "/swagger-ui/**").hasRole("OWNER")
                        .anyRequest().denyAll())
                .build();
    }

    private static boolean validOwnerToken(String token) {
        return token.matches("[A-Za-z0-9_-]{32,128}");
    }

    private static final class OwnerTokenFilter extends OncePerRequestFilter {
        private final byte[] expected;

        private OwnerTokenFilter(String token) {
            expected = validOwnerToken(token)
                    ? token.getBytes(StandardCharsets.US_ASCII)
                    : null;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                FilterChain chain) throws ServletException, IOException {
            if (request.getRequestURI().startsWith(request.getContextPath() + "/api/admin/ai/")) {
                response.setHeader("Cache-Control", "no-store");
            }
            String supplied = request.getHeader("X-WorkDone-Owner-Token");
            if (expected != null && supplied != null && supplied.length() == expected.length
                    && MessageDigest.isEqual(expected, supplied.getBytes(StandardCharsets.UTF_8))) {
                var context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                        "owner", null, AuthorityUtils.createAuthorityList("ROLE_OWNER")));
                SecurityContextHolder.setContext(context);
            }
            chain.doFilter(request, response);
        }
    }
}
