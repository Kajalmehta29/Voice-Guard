package com.voiceguard.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.voiceguard.common.GlobalExceptionHandler;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.io.IOException;
import java.util.List;

@Configuration
@EnableMethodSecurity
@EnableConfigurationProperties(VoiceGuardSecurityProperties.class)
public class SecurityConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtService jwtService,
            IngestionClientRepository ingestionClientRepository,
            ObjectMapper objectMapper,
            CorsConfigurationSource corsConfigurationSource
    ) throws Exception {
        JwtAuthenticationFilter jwtFilter = new JwtAuthenticationFilter(jwtService);
        ApiKeyAuthenticationFilter apiKeyFilter = new ApiKeyAuthenticationFilter(ingestionClientRepository);

        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET,
                                "/", "/index.html", "/favicon.ico", "/assets/**",
                                "/login", "/calls", "/calls/*", "/violations",
                                "/policies", "/monitoring", "/audit-logs").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/login").permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/info").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/auth/me").hasAnyRole("ADMIN", "REVIEWER", "AUDITOR")
                        .requestMatchers(HttpMethod.POST, "/api/v1/calls", "/api/v1/calls/bulk").hasRole("INGESTION_CLIENT")
                        .requestMatchers(HttpMethod.POST, "/api/v1/calls/*/reprocess").hasAnyRole("ADMIN", "REVIEWER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/calls", "/api/v1/calls/**").hasAnyRole("ADMIN", "REVIEWER", "AUDITOR")
                        .requestMatchers(HttpMethod.GET, "/api/v1/violations", "/api/v1/violations/**").hasAnyRole("ADMIN", "REVIEWER", "AUDITOR")
                        .requestMatchers(HttpMethod.POST, "/api/v1/violations/*/reviews").hasAnyRole("ADMIN", "REVIEWER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/dashboard/**").hasAnyRole("ADMIN", "REVIEWER", "AUDITOR")
                        .requestMatchers(HttpMethod.GET, "/api/v1/policies").hasAnyRole("ADMIN", "REVIEWER", "AUDITOR")
                        .requestMatchers(HttpMethod.POST, "/api/v1/policies").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/api/v1/policies/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PATCH, "/api/v1/policies/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/v1/monitoring/queue", "/api/v1/monitoring/workers", "/api/v1/monitoring/latency").hasAnyRole("ADMIN", "REVIEWER", "AUDITOR")
                        .requestMatchers(HttpMethod.GET, "/api/v1/monitoring/dlq").hasAnyRole("ADMIN", "REVIEWER")
                        .requestMatchers(HttpMethod.POST, "/api/v1/monitoring/dlq/*/requeue").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/v1/monitoring/retention/purge").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/v1/audit-logs").hasAnyRole("ADMIN", "REVIEWER", "AUDITOR")
                        .anyRequest().authenticated()
                )
                .exceptionHandling(eh -> eh
                        .authenticationEntryPoint((req, res, ex) ->
                                writeProblem(res, objectMapper, HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED",
                                        "Valid JWT bearer token or X-API-Key header is required"))
                        .accessDeniedHandler((req, res, ex) ->
                                writeProblem(res, objectMapper, HttpStatus.FORBIDDEN, "ACCESS_DENIED",
                                        "You do not have permission to access this resource"))
                )
                .addFilterBefore(apiKeyFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(jwtFilter, ApiKeyAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource(VoiceGuardSecurityProperties properties) {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(properties.getCorsAllowedOrigins());
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-API-Key", "Idempotency-Key", "X-Correlation-Id"));
        config.setExposedHeaders(List.of("X-Correlation-Id"));
        config.setAllowCredentials(false);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    private void writeProblem(
            HttpServletResponse response,
            ObjectMapper objectMapper,
            HttpStatus status,
            String errorCode,
            String detail
    ) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        ProblemDetail problem = GlobalExceptionHandler.buildProblem(status, errorCode, detail, null);
        objectMapper.writeValue(response.getOutputStream(), problem);
    }
}
