package com.gymvip.features.auth.application.impl;

import com.gymvip.features.auth.dto.PasswordResetConfirmRequest;
import com.gymvip.features.auth.dto.PasswordResetRequest;
import com.gymvip.features.auth.dto.PasswordResetConfirmResponse;
import com.gymvip.features.auth.dto.PasswordResetResponse;
import com.gymvip.entity.Account;
import com.gymvip.entity.PasswordResetToken;
import com.gymvip.exception.InvalidCredentialsException;
import com.gymvip.exception.TooManyRequestsException;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.PasswordResetTokenRepository;
import com.gymvip.repository.SessionRepository;
import com.gymvip.features.reporting.application.AuditService;
import com.gymvip.features.communications.application.CommsServiceClient;
import com.gymvip.features.auth.application.PasswordResetService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import java.util.UUID;
import com.gymvip.security.BoundedAttemptStore;
import org.springframework.scheduling.annotation.Scheduled;

@Service
public class PasswordResetServiceImpl implements PasswordResetService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetServiceImpl.class);
    public static final String GENERIC_RESET_MSG = "Si el correo electrónico está registrado, se han enviado las instrucciones para restablecer la contraseña.";

    private final AccountRepository accountRepository;
    private final SessionRepository sessionRepository;
    private final PasswordResetTokenRepository tokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;
    private final CommsServiceClient commsServiceClient;
    private final String resetBaseUrl;
    @Autowired(required = false)
    private com.gymvip.features.members.application.MemberAccessService memberAccess;
    @Autowired(required = false)
    private JdbcTemplate jdbcTemplate;

    // Independent bounded budgets; no IP/email/token is retained as a raw cache key.
    private BoundedAttemptStore accountResetBudget = new BoundedAttemptStore(Clock.systemUTC(), 10_000, Duration.ofMinutes(15));
    private BoundedAttemptStore ipResetBudget = new BoundedAttemptStore(Clock.systemUTC(), 10_000, Duration.ofMinutes(15));
    private BoundedAttemptStore ownResetBudget = new BoundedAttemptStore(Clock.systemUTC(), 10_000, Duration.ofMinutes(1));
    private int ipResetMaxAttempts = 30;

    @Autowired
    public void configureBudgets(@Value("${auth.rate-limit.max-entries:${AUTH_RATE_LIMIT_MAX_ENTRIES:10000}}") int capacity,
                                 @Value("${auth.rate-limit.reset-ip-max-attempts:${AUTH_RATE_LIMIT_RESET_IP_MAX_ATTEMPTS:30}}") int ipLimit) {
        if (ipLimit < 3 || ipLimit > 100_000) throw new IllegalArgumentException("Invalid recovery IP limit");
        accountResetBudget = new BoundedAttemptStore(Clock.systemUTC(), capacity, Duration.ofMinutes(15));
        ipResetBudget = new BoundedAttemptStore(Clock.systemUTC(), capacity, Duration.ofMinutes(15));
        ownResetBudget = new BoundedAttemptStore(Clock.systemUTC(), capacity, Duration.ofMinutes(1));
        ipResetMaxAttempts = ipLimit;
    }

    public PasswordResetServiceImpl(
            AccountRepository accountRepository,
            SessionRepository sessionRepository,
            PasswordResetTokenRepository tokenRepository,
            PasswordEncoder passwordEncoder,
            AuditService auditService,
            CommsServiceClient commsServiceClient,
            @Value("${PASSWORD_RESET_BASE_URL:${app.password-reset.base-url:https://gymvip.pe/reset-password}}") String resetBaseUrl
    ) {
        this.accountRepository = accountRepository;
        this.sessionRepository = sessionRepository;
        this.tokenRepository = tokenRepository;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
        this.commsServiceClient = commsServiceClient;
        this.resetBaseUrl = resetBaseUrl;
    }

    @Override
    @Transactional
    public PasswordResetResponse requestReset(PasswordResetRequest request, String ipAddress) {
        return requestResetInternal(request, ipAddress, false);
    }

    @Override
    @Transactional
    public PasswordResetResponse requestOwnReset(String actor, String ipAddress) {
        String actorKey = actor.trim().toLowerCase(Locale.ROOT);
        if (!ownResetBudget.tryAcquire(actorKey, 1)) {
            throw new TooManyRequestsException("Espera un minuto antes de solicitar otro enlace.");
        }
        try {
            requestResetInternal(new PasswordResetRequest(actor), ipAddress, true);
        } catch (com.gymvip.exception.AccountEmailUnavailableException unavailable) {
            // A failed delivery must allow recovery; account/IP abuse budgets still apply.
            ownResetBudget.success(actorKey);
            throw unavailable;
        }
        return new PasswordResetResponse("Enviamos un enlace a tu correo registrado. Revisa tu bandeja de entrada y Spam. El enlace vence en 15 minutos.");
    }

    private PasswordResetResponse requestResetInternal(PasswordResetRequest request, String ipAddress, boolean requireDispatch) {
        String email = request.email() != null ? request.email().trim().toLowerCase(Locale.ROOT) : "";
        checkRateLimit(email, ipAddress);

        var memberAccounts = accountRepository.findByVerifiedMemberEmail(email);
        Account account = memberAccounts.size() == 1 ? memberAccounts.getFirst() : null;
        if (account == null && memberAccounts.isEmpty()) {
            account = accountRepository.findByEmailIgnoreCase(email)
                    .filter(candidate -> !candidate.getRoles().contains("CLIENTE")
                            || (candidate.isDirectoryOnly() && !candidate.isFirstAccessPassword())).orElse(null);
        }

        // Anti-enumeración: si no existe o está inactivo, responder con mensaje neutro sin error
        if (account == null || !"ACTIVO".equalsIgnoreCase(account.getStatus())) {
            if (requireDispatch) {
                throw new InvalidCredentialsException("No se pudo verificar el correo registrado de tu cuenta.");
            }
            log.info("[PASSWORD RESET] Solicitud para correo no existente o inactivo (respuesta neutra)");
            return new PasswordResetResponse(GENERIC_RESET_MSG);
        }

        // Generar token aleatorio criptográficamente seguro (32 bytes hex = 64 caracteres)
        byte[] randomBytes = new byte[32];
        new SecureRandom().nextBytes(randomBytes);
        StringBuilder rawTokenBuilder = new StringBuilder();
        for (byte b : randomBytes) {
            rawTokenBuilder.append(String.format("%02x", b));
        }
        String rawToken = rawTokenBuilder.toString();
        String tokenHash = sha256Hex(rawToken);

        // Invalidar tokens anteriores activos de la cuenta
        tokenRepository.invalidateActiveTokensForAccount(account.getId());

        // Almacenar únicamente el hash del token con TTL de 15 minutos
        LocalDateTime nowUtc = LocalDateTime.now(ZoneOffset.UTC);
        LocalDateTime expiresAt = LocalDateTime.now().plusMinutes(15);
        PasswordResetToken tokenEntity = new PasswordResetToken(
                UUID.randomUUID(),
                account.getId(),
                tokenHash,
                expiresAt
        );
        tokenRepository.save(tokenEntity);
        tokenRepository.flush();
        if (jdbcTemplate != null) {
            jdbcTemplate.update(
                    "UPDATE password_reset_tokens SET created_at = ?, expires_at = ? WHERE id = ?",
                    nowUtc,
                    nowUtc.plusMinutes(15),
                    tokenEntity.getId()
            );
        }

        // Construir enlace de recuperación
        String resetLink = resetBaseUrl + "#token=" + rawToken;

        // Despachar email vía microservicio de comunicaciones
        var dispatch = commsServiceClient.sendPasswordResetEmail(email, resetLink, rawToken, "GYM VIP");
        if (!dispatch.dispatched()) {
            tokenRepository.invalidateActiveTokensForAccount(account.getId());
            log.warn("[PASSWORD RESET] No se pudo despachar la recuperación; token invalidado");
            if (requireDispatch) {
                throw new com.gymvip.exception.AccountEmailUnavailableException();
            }
        }

        auditService.recordEvent(
                account.getEmail(),
                "PASSWORD_RESET_REQUESTED",
                "Account",
                account.getId().toString(),
                "Solicitud de restablecimiento de contraseña generada (TTL 15 min)"
        );

        return new PasswordResetResponse(GENERIC_RESET_MSG);
    }

    @Override
    @Transactional
    public PasswordResetConfirmResponse confirmReset(PasswordResetConfirmRequest request, String ipAddress) {
        String rawToken = request.token() != null ? request.token().trim() : "";
        if (rawToken.isBlank()) {
            throw new InvalidCredentialsException("El token de recuperación es inválido o ha expirado.");
        }

        String tokenHash = sha256Hex(rawToken);
        PasswordResetToken token = tokenRepository.findByTokenHash(tokenHash)
                .orElseThrow(() -> new InvalidCredentialsException("El token de recuperación es inválido o ha expirado."));

        if (!isTokenValidConsistent(token)) {
            throw new InvalidCredentialsException("El token de recuperación es inválido o ha expirado.");
        }

        String newPassword = request.newPassword() != null ? request.newPassword() : "";
        validatePasswordStrength(newPassword);

        Account account = accountRepository.findById(token.getAccountId())
                .orElseThrow(() -> new InvalidCredentialsException("La cuenta asociada al token no fue encontrada."));
        if (!"ACTIVO".equalsIgnoreCase(account.getStatus())) {
            throw new InvalidCredentialsException("La cuenta no está activa. Contacta a Recepción.");
        }
        if (passwordEncoder.matches(newPassword, account.getPasswordHash())) {
            throw new IllegalArgumentException("Elige una contraseña diferente de la anterior.");
        }

        // Actualizar contraseña de la cuenta
        account.setPasswordHash(passwordEncoder.encode(newPassword));
        account.setMustChangePassword(false);
        account.setTemporaryPasswordExpiresAt(null);
        account.setUpdatedAt(LocalDateTime.now());
        accountRepository.save(account);

        // Consumir el token (un solo uso)
        token.setUsedAt(LocalDateTime.now());
        tokenRepository.save(token);
        tokenRepository.invalidateActiveTokensForAccount(account.getId());

        // Invalidar de inmediato todas las sesiones anteriores activas
        sessionRepository.deleteByAccountId(account.getId());
        if (memberAccess != null) {
            memberAccess.passwordChanged(account.getId(), account.getEmail());
        }

        auditService.recordEvent(
                account.getEmail(),
                "PASSWORD_RESET_CONFIRMED",
                "Account",
                account.getId().toString(),
                "Contraseña restablecida exitosamente. Sesiones previas revocadas."
        );

        return new PasswordResetConfirmResponse(
                true,
                "Contraseña actualizada exitosamente. Inicie sesión con sus nuevas credenciales."
        );
    }

    private void validatePasswordStrength(String password) {
        com.gymvip.features.auth.application.AccountPasswordPolicy.validate(password);
    }

    private String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Error al calcular hash SHA-256", e);
        }
    }

    private synchronized void checkRateLimit(String account, String ip) {
        String peer = ip == null || ip.isBlank() ? "unknown" : ip;
        if (!ipResetBudget.tryAcquire(peer, ipResetMaxAttempts)
                || !accountResetBudget.tryAcquire("account:" + account, 3)) {
            throw new TooManyRequestsException("Demasiadas solicitudes de recuperación. Por favor intente nuevamente en 15 minutos.", 900L);
        }
    }

    @Scheduled(fixedDelay = 30_000)
    public void expireIdleRecoveryBudgets() {
        accountResetBudget.expire(); ipResetBudget.expire(); ownResetBudget.expire();
    }

    private boolean isTokenValidConsistent(PasswordResetToken token) {
        if (token.isUsed()) {
            return false;
        }
        if (jdbcTemplate != null && token.getId() != null) {
            try {
                LocalDateTime rawExpiresAt = jdbcTemplate.query(
                        "SELECT expires_at FROM password_reset_tokens WHERE id = ?",
                        rs -> rs.next() ? rs.getObject(1, LocalDateTime.class) : null,
                        token.getId()
                );
                if (rawExpiresAt != null) {
                    return rawExpiresAt.isAfter(LocalDateTime.now(ZoneOffset.UTC));
                }
            } catch (Exception ignored) {
                // Fallback a entidad JPA en entornos de mock aislados
            }
        }
        return token.isValid();
    }
}
