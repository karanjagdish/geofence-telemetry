package com.geofence.telemetry.config;

import com.geofence.telemetry.common.ProblemCode;
import com.geofence.telemetry.common.ProblemResponseWriter;
import com.geofence.telemetry.observability.RequestCorrelationFilter;
import com.geofence.telemetry.security.JwtAuthenticationFilter;
import com.geofence.telemetry.security.JwtTokenService;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.web.context.WebServerInitializedEvent;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    private final AtomicInteger managementPort = new AtomicInteger(-1);

    @EventListener
    public void onWebServerInitialized(WebServerInitializedEvent event) {
        if ("management".equals(event.getApplicationContext().getServerNamespace())) {
            managementPort.set(event.getWebServer().getPort());
        }
    }

    @Bean
    public FilterRegistrationBean<RequestCorrelationFilter> requestCorrelationFilterRegistration() {
        FilterRegistrationBean<RequestCorrelationFilter> registration =
                new FilterRegistrationBean<>(new RequestCorrelationFilter());
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        registration.addUrlPatterns("/*");
        return registration;
    }

    @Bean
    public AuthenticationEntryPoint problemAuthenticationEntryPoint(
            ProblemResponseWriter problemWriter) {
        return (request, response, authException) ->
                problemWriter.write(
                        response,
                        request,
                        ProblemCode.UNAUTHENTICATED,
                        "Valid bearer token is required");
    }

    @Bean
    public AccessDeniedHandler problemAccessDeniedHandler(ProblemResponseWriter problemWriter) {
        return (request, response, accessDeniedException) ->
                problemWriter.write(
                        response,
                        request,
                        ProblemCode.FORBIDDEN,
                        "You do not have permission to perform this action");
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtTokenService jwtTokenService,
            AuthenticationEntryPoint authenticationEntryPoint,
            AccessDeniedHandler accessDeniedHandler)
            throws Exception {
        JwtAuthenticationFilter jwtFilter = new JwtAuthenticationFilter(jwtTokenService);
        return http.csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(
                        session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(
                        ex ->
                                ex.authenticationEntryPoint(authenticationEntryPoint)
                                        .accessDeniedHandler(accessDeniedHandler))
                .authorizeHttpRequests(
                        auth ->
                                auth.requestMatchers(
                                                request ->
                                                        request.getLocalPort()
                                                                        == managementPort.get()
                                                                && request.getRequestURI()
                                                                        .startsWith("/actuator"))
                                        .permitAll()
                                        .requestMatchers(HttpMethod.GET, "/health")
                                        .permitAll()
                                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/login")
                                        .permitAll()
                                        .requestMatchers(HttpMethod.POST, "/api/v1/reports/batch")
                                        .hasRole("INGEST")
                                        .requestMatchers(HttpMethod.GET, "/api/v1/stats")
                                        .hasAnyRole("INGEST", "OPERATOR", "SUPERVISOR")
                                        .requestMatchers("/api/v1/zones", "/api/v1/zones/**")
                                        .hasAnyRole("OPERATOR", "SUPERVISOR")
                                        .requestMatchers("/api/v1/assets/**")
                                        .hasAnyRole("OPERATOR", "SUPERVISOR")
                                        .requestMatchers("/api/v1/alerts/**")
                                        .hasAnyRole("OPERATOR", "SUPERVISOR")
                                        .requestMatchers("/api/v1/live/**")
                                        .hasAnyRole("OPERATOR", "SUPERVISOR")
                                        .anyRequest()
                                        .authenticated())
                .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }
}
