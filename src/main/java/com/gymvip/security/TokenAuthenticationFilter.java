package com.gymvip.security;

import com.gymvip.entity.Account;
import com.gymvip.entity.Session;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.SessionRepository;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

@Component
public class TokenAuthenticationFilter extends OncePerRequestFilter {

    private final SessionRepository sessionRepository;
    private final AccountRepository accountRepository;
    private final JwtService jwtService;

    public TokenAuthenticationFilter(SessionRepository sessionRepository,
                                   AccountRepository accountRepository,
                                   JwtService jwtService) {
        this.sessionRepository = sessionRepository;
        this.accountRepository = accountRepository;
        this.jwtService = jwtService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String token = resolveToken(request);

        if (token != null) {
            Optional<Claims> claimsOpt = jwtService.validateAndExtractClaims(token);
            if (claimsOpt.isPresent()) {
                Claims claims = claimsOpt.get();
                String sessionId = claims.getId();

                Optional<Session> sessionOpt = sessionRepository.findById(sessionId);
                if (sessionOpt.isPresent()) {
                    Session session = sessionOpt.get();
                    if (session.getExpiresAt().isAfter(LocalDateTime.now())) {
                        Optional<Account> accountOpt = accountRepository.findById(session.getAccountId());
                        if (accountOpt.isPresent() && ("ACTIVO".equalsIgnoreCase(accountOpt.get().getStatus()) ||
                                ("PENDIENTE_ACTIVACION".equals(accountOpt.get().getStatus())
                                        && accountOpt.get().isMustChangePassword()
                                        && accountOpt.get().getRoles().contains("CLIENTE")))) {
                            Account account = accountOpt.get();
                            if (account.isMustChangePassword()) {
                                boolean expired = account.getTemporaryPasswordExpiresAt() != null &&
                                        !account.getTemporaryPasswordExpiresAt().isAfter(LocalDateTime.now(java.time.ZoneOffset.UTC));
                                boolean allowed = java.util.Set.of(
                                        "/api/v1/member-app/session",
                                        "/api/v1/member-app/password",
                                        "/api/v1/member-app/first-password",
                                        "/api/v1/member-app/consents",
                                        "/api/v1/auth/me",
                                        "/api/v1/auth/logout"
                                ).contains(request.getRequestURI());
                                if (account.isFirstAccessPassword()) {
                                    String path = request.getRequestURI();
                                    allowed = ("GET".equals(request.getMethod()) &&
                                            java.util.Set.of("/api/v1/auth/me", "/api/v1/member-app/session").contains(path))
                                            || ("POST".equals(request.getMethod()) &&
                                            java.util.Set.of("/api/v1/auth/first-password", "/api/v1/auth/logout").contains(path));
                                }
                                if (expired || !allowed) {
                                    response.setStatus(expired ? 401 : 403);
                                    response.setContentType("application/json");
                                    response.getWriter().write("{\"message\":\"Crea tu nueva contraseña antes de continuar. Si venció la temporal, solicita otra invitación.\"}");
                                    return;
                                }
                            }
                            if (PermissionCatalog.isSuperAdmin(account.getRoles()) && !account.isMfaEnabled() &&
                                    !java.util.Set.of("/api/v1/auth/me", "/api/v1/auth/logout",
                                            "/api/v1/security/mfa/enroll", "/api/v1/security/mfa/verify").contains(request.getRequestURI())) {
                                response.setStatus(403);
                                response.setContentType("application/json");
                                response.getWriter().write("{\"code\":\"MFA_ENROLLMENT_REQUIRED\",\"message\":\"Configura MFA para continuar.\"}");
                                return;
                            }
                            if (account.isDirectoryOnly() && !directoryRequestAllowed(request)) {
                                response.setStatus(403);
                                response.setContentType("application/json");
                                response.getWriter().write("{\"code\":\"MEMBERSHIP_REQUIRED\",\"message\":\"Necesitas una membresía para esta función.\"}");
                                return;
                            }
                            java.util.List<SimpleGrantedAuthority> authorities = new java.util.ArrayList<>();
                            PermissionCatalog.compatibleRoles(account.getRoles()).stream()
                                    .map(role -> new SimpleGrantedAuthority("ROLE_" + role.toUpperCase()))
                                    .forEach(authorities::add);
                            PermissionCatalog.resolvePermissions(account.getRoles()).stream()
                                    .map(SimpleGrantedAuthority::new)
                                    .forEach(authorities::add);

                            UsernamePasswordAuthenticationToken authentication =
                                    new UsernamePasswordAuthenticationToken(account.getEmail(), null, authorities);
                            authentication.setDetails(sessionId);
                            SecurityContextHolder.getContext().setAuthentication(authentication);
                        }
                    } else {
                        // Purga reactiva de sesiones expiradas en base de datos
                        sessionRepository.delete(session);
                    }
                }
            } else {
                // Si el token expiró pero poseía firma auténtica, purgar reactivamente la sesión de base de datos
                jwtService.extractSessionIdIfValidSignature(token).ifPresent(sessionId -> {
                    sessionRepository.findById(sessionId).ifPresent(session -> {
                        if (session.getExpiresAt().isBefore(LocalDateTime.now())) {
                            sessionRepository.delete(session);
                        }
                    });
                });
            }
        }

        filterChain.doFilter(request, response);
    }

    private boolean directoryRequestAllowed(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (("GET".equals(request.getMethod()) || "PUT".equals(request.getMethod())) && path.equals("/api/v1/preferences")) return true;
        if ("POST".equals(request.getMethod()) && path.equals("/api/v1/directory/membership-intents")) return true;
        if ("GET".equals(request.getMethod()) && (path.equals("/api/v1/directory/membership-intents/current") || path.matches("/api/v1/directory/membership-intents/[0-9a-fA-F-]{36}"))) return true;
        return ("GET".equals(request.getMethod()) && (
                    path.equals("/api/v1/auth/me") || path.equals("/api/v1/member-app/session") || path.startsWith("/api/v1/public/")
                    || path.equals("/api/v1/enterprise/gyms") || path.equals("/api/v1/legal/documents")
                    || path.equals("/api/v1/app/releases/latest")
                    || path.matches("/api/v1/gyms/[^/]+/reviews")))
                || ("POST".equals(request.getMethod()) && List.of("/api/v1/auth/first-password",
                    "/api/v1/auth/logout", "/api/v1/auth/revoke-all-sessions").contains(path));
    }

    private String resolveToken(HttpServletRequest request) {
        String bearerToken = request.getHeader("Authorization");
        if (bearerToken != null && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7).trim();
        }
        String customHeader = request.getHeader("X-Auth-Token");
        if (customHeader != null && !customHeader.isBlank()) {
            return customHeader.trim();
        }
        return null;
    }
}
