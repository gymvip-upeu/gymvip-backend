package com.gymvip.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.dto.ErrorResponse;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.autoconfigure.security.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private final TokenAuthenticationFilter tokenAuthenticationFilter;
    private final ObjectMapper objectMapper;

    @Value("${cors.allowed-origins:http://localhost:5173,http://127.0.0.1:5173,http://localhost:3000}")
    private String allowedOrigins;

    @Value("${cors.public-allowed-origins:https://gymvip.vercel.app}")
    private String publicAllowedOrigins = "https://gymvip.vercel.app";

    public SecurityConfig(TokenAuthenticationFilter tokenAuthenticationFilter, ObjectMapper objectMapper) {
        this.tokenAuthenticationFilter = tokenAuthenticationFilter;
        this.objectMapper = objectMapper;
    }

    @Bean
    @Order(1)
    public SecurityFilterChain prometheusSecurityFilterChain(
            HttpSecurity http, @Value("${GYMVIP_METRICS_TOKEN:}") String metricsToken) throws Exception {
        return http.securityMatcher(EndpointRequest.to("prometheus"))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().access((authentication, context) -> {
                    String header = context.getRequest().getHeader("Authorization");
                    boolean allowed = !metricsToken.isBlank() && header != null && MessageDigest.isEqual(
                            ("Bearer " + metricsToken).getBytes(StandardCharsets.UTF_8),
                            header.getBytes(StandardCharsets.UTF_8));
                    return new org.springframework.security.authorization.AuthorizationDecision(allowed);
                }))
                .build();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                /*
                 * JUSTIFICACIÓN TÉCNICA CSRF DESHABILITADO:
                 * La arquitectura de GYMVIP es una API REST stateless (SessionCreationPolicy.STATELESS)
                 * basada en tokens Bearer enviados en cabeceras HTTP ('Authorization: Bearer <token>'
                 * o 'X-Auth-Token'). No se hace uso de cookies de sesión automáticas en el navegador
                 * para la autenticación de peticiones REST, lo que neutraliza vectores de ataque CSRF.
                 */
                .csrf(csrf -> csrf.disable())
                .headers(headers -> headers
                        .frameOptions(frame -> frame.sameOrigin())
                        .contentTypeOptions(contentType -> {})
                )
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(authenticationEntryPoint())
                        .accessDeniedHandler(accessDeniedHandler())
                )
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/prometheus", "/actuator/prometheus/**").denyAll()
                        .requestMatchers("/api/v1/auth/login", "/api/v1/auth/mfa/verify-login", "/api/v1/auth/logout", "/api/v1/auth/activate", "/api/v1/auth/password-reset/**").permitAll()
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers("/", "/api/v1/health", "/api/v1/health/**", "/health", "/health/**", "/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/payments/culqi/webhook").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/payments/mercadopago/*/webhook").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/attendance/agenda/export").hasAnyRole("SUPER_ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","ADMIN","GERENTE")
                        .requestMatchers(HttpMethod.GET, "/api/v1/enterprise/gyms", "/api/v1/public/**", "/api/v1/legal/documents", "/api/v1/app/releases/latest", "/api/v1/gyms/*/reviews", "/api/v1/group-promotions").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/public/company-requests", "/api/v1/public/company-activation",
                                "/api/v1/public/company-ruc/lookup",
                                "/api/v1/public/company-requests/*/devices",
                                "/api/v1/public/member-signups", "/api/v1/public/member-signups/*/verify",
                                "/api/v1/public/privacy-requests", "/api/v1/public/privacy-requests/status").permitAll()
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/public/company-requests/*/devices/*").permitAll()
                        .requestMatchers("/error").permitAll()
                        .requestMatchers("/api/v1/platform/export/**").hasAnyRole("SUPER_ADMIN", "ADMIN_EMPRESA", "GERENTE_GENERAL", "AUDITOR_EMPRESA", "ADMIN", "GERENTE", "AUDITOR")
                        .requestMatchers("/api/v1/platform/**").hasRole("SUPER_ADMIN")
                        .requestMatchers("/api/v1/organization/commercial-profile/**").hasAnyRole("SUPER_ADMIN", "ADMIN", "ADMIN_EMPRESA", "GERENTE_GENERAL", "GERENTE")
                        .requestMatchers("/api/v1/group-enrollments/**").authenticated()
                        .requestMatchers("/api/v1/directory/membership-intents/**").hasRole("CLIENTE")
                        .requestMatchers("/api/v1/member/membership-transfers", "/api/v1/member/membership-transfers/**").hasRole("CLIENTE")
                        .requestMatchers("/api/v1/membership-transfers", "/api/v1/membership-transfers/**").hasAuthority("memberships.renew")
                        .requestMatchers(HttpMethod.POST, "/api/v1/gyms/*/reviews").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/gyms/*/reviews/*/reply").hasAnyRole("SUPER_ADMIN", "ADMIN", "ADMIN_EMPRESA", "GERENTE_GENERAL", "GERENTE_SEDE", "GERENTE")
                        .requestMatchers(HttpMethod.POST, "/api/v1/group-promotions/**").hasAnyRole("SUPER_ADMIN", "ADMIN", "ADMIN_EMPRESA", "GERENTE_GENERAL", "GERENTE_SEDE", "GERENTE")
                         .requestMatchers("/api/v1/organization/commercial-changes/**", "/api/v1/organization/financials/**", "/api/v1/organization/commission-settlements/**", "/api/v1/support/**").authenticated()
                        .requestMatchers("/api/v1/preferences", "/api/v1/preferences/**").authenticated()
                        .requestMatchers("/api/v1/rbac", "/api/v1/rbac/**").authenticated()
                        .requestMatchers("/api/v1/security/mfa/**").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/security/accounts/*/recovery", "/api/v1/security/members/*/recovery").authenticated()
                        .requestMatchers("/api/v1/security/privileged/**").hasRole("SUPER_ADMIN")
                        .requestMatchers("/api/v1/training/**").authenticated()
                        // Read-only campaign roles and scope are checked by the controller and live service.
                        .requestMatchers(HttpMethod.GET, "/api/v1/crm/campaigns", "/api/v1/crm/campaigns/*").authenticated()
                        .requestMatchers(HttpMethod.GET,"/api/v1/enterprise/ops/hr/shifts","/api/v1/enterprise/ops/hr/shifts/*/schedule-history").authenticated()
                        .requestMatchers(HttpMethod.POST,"/api/v1/enterprise/ops/hr/shifts","/api/v1/enterprise/ops/hr/shifts/*/commands").authenticated()
                        // Resource services apply live role/permission and tenant checks, including assigned-only coaches.
                        .requestMatchers("/api/v1/loyalty/benefit-agenda", "/api/v1/loyalty/benefit-agenda/**").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/loyalty/benefits", "/api/v1/loyalty/benefits/*", "/api/v1/loyalty/benefit-requests").authenticated()
                        .requestMatchers("/api/v1/supplements/stock", "/api/v1/supplements/stock/**", "/api/v1/supplements/*/stock/**").authenticated()
                        .requestMatchers("/api/v1/member-app/session", "/api/v1/member-app/password", "/api/v1/member-app/faqs", "/api/v1/member-app/services", "/api/v1/member-app/inbox", "/api/v1/member-app/inbox/unread-count", "/api/v1/member-app/inbox/*/schedule", "/api/v1/member-app/inbox/*/schedule/push-eligibility", "/api/v1/member-app/inbox/*/schedule/notice", "/api/v1/member-app/schedule-devices", "/api/v1/member-app/schedule-devices/unregister", "/api/v1/member-app/inbox/*/read", "/api/v1/member-app/inbox/*/archive").authenticated()
                        .requestMatchers("/api/v1/member-app/**").hasAnyRole("CLIENTE", "SUPER_ADMIN", "ADMIN", "ADMIN_EMPRESA", "GERENTE", "GERENTE_GENERAL", "GERENTE_SEDE", "RECEPCION", "AUDITOR", "AUDITOR_EMPRESA")
                        .requestMatchers(HttpMethod.GET, "/api/v1/catalog/supplements").access(AuthorizationManagers.anyOf(
                                AuthorityAuthorizationManager.hasAnyRole("SUPER_ADMIN", "ADMIN", "ADMIN_EMPRESA", "GERENTE", "GERENTE_GENERAL", "GERENTE_SEDE", "RECEPCION", "CLIENTE"),
                                AuthorizationManagers.allOf(AuthorityAuthorizationManager.hasRole("CAJERO"),
                                        AuthorityAuthorizationManager.hasAuthority("orders.dispatch"), AuthorityAuthorizationManager.hasAuthority("payments.create"))))
                        .requestMatchers(HttpMethod.GET,
                                "/api/v1/catalog/products",
                                "/api/v1/catalog/options",
                                "/api/v1/catalog/supplements",
                                "/api/v1/catalog/supplements/*",
                                "/api/v1/catalog/supplements/*/images/**",
                                "/api/v1/catalog/promotions",
                                "/api/v1/catalog/promotions/*")
                        .hasAnyRole("CLIENTE", "SUPER_ADMIN", "ADMIN", "ADMIN_EMPRESA", "GERENTE", "GERENTE_GENERAL", "GERENTE_SEDE", "RECEPCION")
                        .requestMatchers("/api/v1/catalog/**").hasAnyRole("SUPER_ADMIN", "ADMIN", "ADMIN_EMPRESA", "GERENTE", "GERENTE_GENERAL", "GERENTE_SEDE", "RECEPCION", "INVENTARIO")
                        .requestMatchers("/api/v1/clients/import/**").hasAnyRole("SUPER_ADMIN", "ADMIN", "ADMIN_EMPRESA")
                        .requestMatchers("/api/v1/data-import/**").hasAnyRole("SUPER_ADMIN", "ADMIN", "ADMIN_EMPRESA", "GERENTE_GENERAL", "GERENTE_SEDE")
                        .requestMatchers(HttpMethod.GET, "/api/v1/clients", "/api/v1/clients/**", "/api/v1/coverage", "/api/v1/coverage/**")
                            .hasAnyRole("SUPER_ADMIN", "ADMIN", "ADMIN_EMPRESA", "GERENTE", "GERENTE_GENERAL", "GERENTE_SEDE", "RECEPCION", "CAJERO", "INVENTARIO", "ENTRENADOR_JEFE", "ENTRENADOR", "AUDITOR", "AUDITOR_EMPRESA")
                        .requestMatchers(HttpMethod.GET, "/api/v1/memberships/payment-links/**")
                            .hasAnyRole("SUPER_ADMIN", "ADMIN", "ADMIN_EMPRESA", "GERENTE", "GERENTE_GENERAL", "GERENTE_SEDE", "RECEPCION", "AUDITOR", "AUDITOR_EMPRESA", "CONTADOR", "CAJERO")
                        .requestMatchers(HttpMethod.GET, "/api/v1/memberships/clients/*/access", "/api/v1/memberships/clients/*/access/**").authenticated()
                        .requestMatchers("/api/v1/dashboard", "/api/v1/dashboard/**").hasAnyRole("SUPER_ADMIN", "ADMIN", "ADMIN_EMPRESA", "GERENTE", "GERENTE_GENERAL", "GERENTE_SEDE", "RECEPCION", "AUDITOR", "AUDITOR_EMPRESA")
                        .requestMatchers("/api/v1/reports", "/api/v1/reports/**").hasAnyRole("SUPER_ADMIN", "ADMIN", "ADMIN_EMPRESA", "GERENTE", "GERENTE_GENERAL", "GERENTE_SEDE", "AUDITOR", "AUDITOR_EMPRESA", "CONTADOR")
                        .requestMatchers(HttpMethod.GET, "/api/v1/system/status", "/system/status", "/api/v1/channels/status")
                            .hasRole("SUPER_ADMIN")
                        .requestMatchers("/api/v1/accounts", "/api/v1/accounts/**").hasAuthority("employees.read")
                        .requestMatchers("/api/v1/incidents", "/api/v1/incidents/**").hasAuthority("incidents.read")
                        .requestMatchers("/api/v1/plans", "/api/v1/plans/**").authenticated()
                        .requestMatchers("/api/v1/enterprise/ops/**", "/api/v1/enterprise/branches/**").authenticated()
                        .requestMatchers("/api/v1/auth/me", "/api/v1/auth/me/**", "/api/v1/auth/first-password", "/api/v1/auth/revoke-other-sessions").authenticated()
                        .anyRequest().hasAnyRole("SUPER_ADMIN", "ADMIN", "ADMIN_EMPRESA", "GERENTE", "GERENTE_GENERAL", "GERENTE_SEDE", "RECEPCION", "CAJERO", "INVENTARIO", "ENTRENADOR_JEFE", "ENTRENADOR")
                )
                .addFilterBefore(tokenAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public org.springframework.security.core.userdetails.UserDetailsService userDetailsService() {
        return username -> {
            throw new org.springframework.security.core.userdetails.UsernameNotFoundException("Autenticación por usuario y contraseña deshabilitada; use JWT Bearer.");
        };
    }

    @Bean
    public AuthenticationEntryPoint authenticationEntryPoint() {
        return (request, response, authException) -> {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            ErrorResponse error = new ErrorResponse(
                    HttpStatus.UNAUTHORIZED.value(),
                    HttpStatus.UNAUTHORIZED.getReasonPhrase(),
                    "UNAUTHORIZED",
                    "Autenticación requerida para acceder al recurso.",
                    request.getRequestURI(),
                    UUID.randomUUID().toString()
            );
            response.getOutputStream().println(objectMapper.writeValueAsString(error));
        };
    }

    @Bean
    public AccessDeniedHandler accessDeniedHandler() {
        return (request, response, accessDeniedException) -> {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            ErrorResponse error = new ErrorResponse(
                    HttpStatus.FORBIDDEN.value(),
                    HttpStatus.FORBIDDEN.getReasonPhrase(),
                    "FORBIDDEN",
                    "Acceso denegado: permisos insuficientes para la operación solicitada.",
                    request.getRequestURI(),
                    UUID.randomUUID().toString()
            );
            response.getOutputStream().println(objectMapper.writeValueAsString(error));
        };
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        List<String> origins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toList());

        config.setAllowedOriginPatterns(origins);
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setExposedHeaders(List.of("X-Correlation-Id", "Authorization", "Retry-After"));
        config.setAllowCredentials(true);

        // The anonymous portal has a separate exact-origin allowlist and never uses cookies.
        CorsConfiguration publicConfig = new CorsConfiguration(config);
        publicConfig.setAllowedOriginPatterns(List.of());
        publicConfig.setAllowedOrigins(java.util.stream.Stream.concat(origins.stream(), Arrays.stream(publicAllowedOrigins.split(",")))
                .map(String::trim).filter(origin -> !origin.isEmpty() && !origin.contains("*"))
                .distinct().toList());
        publicConfig.setAllowedMethods(List.of("GET", "POST", "DELETE", "OPTIONS"));
        publicConfig.setAllowCredentials(false);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/v1/public/**", publicConfig);
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}
