package com.meet.redgreen.config;

import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.auth.SessionRepository;
import com.meet.redgreen.filter.SessionAuthFilter;
import com.meet.redgreen.util.TokenCipher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import java.nio.charset.StandardCharsets;
import java.time.Clock;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public TokenCipher tokenCipher(AppProperties properties) {
        return new TokenCipher(properties.tokenEncryptionKey());
    }

    /**
     * Suppresses Spring Boot's auto-generated development user/password.
     * Password authentication is not used (GitHub OAuth + DB-backed sessions only).
     */
    @Bean
    public UserDetailsService userDetailsService() {
        return username -> {
            throw new UsernameNotFoundException("Password authentication is disabled");
        };
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            SessionRepository sessionRepository,
            AppProperties properties,
            Clock clock
    ) throws Exception {
        SessionAuthFilter sessionAuthFilter = new SessionAuthFilter(sessionRepository, properties, clock);
        AppException.Unauthorized unauthorized = new AppException.Unauthorized();
        AppException.Forbidden forbidden = new AppException.Forbidden();

        return http
                // NOTE: CORS is intentionally omitted because the planned JTE frontend is served same-origin.
                // If a separate-origin frontend is introduced later, configure credentialed CORS for
                // properties.normalizedFrontendOrigin() before authentication.
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/api/v1/auth/github/login",
                                "/api/v1/auth/github/callback",
                                "/api/v1/github/setup",
                                "/webhooks/github",
                                "/api/v1/errors",
                                "/api/v1/approvals/**",
                                "/internal/otlp/resolve",
                                "/actuator/health",
                                "/login",
                                "/setup/pending",
                                "/css/**",
                                "/js/**",
                                "/images/**",
                                "/favicon.svg",
                                "/favicon.ico"
                        ).permitAll()
                        .anyRequest().authenticated()
                )
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, authException) -> {
                            String uri = request.getRequestURI();
                            String contextPath = request.getContextPath();
                            if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
                                uri = uri.substring(contextPath.length());
                            }
                            String accept = request.getHeader("Accept");
                            boolean isBrowserPage = "GET".equalsIgnoreCase(request.getMethod())
                                    && !uri.startsWith("/api/")
                                    && !uri.startsWith("/webhooks/")
                                    && accept != null
                                    && accept.contains(MediaType.TEXT_HTML_VALUE);
                            if (isBrowserPage) {
                                response.sendRedirect("/login");
                                return;
                            }
                            response.setStatus(unauthorized.status().value());
                            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                            response.getWriter().write("{\"error\":\"" + unauthorized.publicMessage() + "\"}");
                        })
                        .accessDeniedHandler((request, response, accessDeniedException) -> {
                            response.setStatus(forbidden.status().value());
                            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                            response.getWriter().write("{\"error\":\"" + forbidden.publicMessage() + "\"}");
                        })
                )
                .addFilterBefore(sessionAuthFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }
}
