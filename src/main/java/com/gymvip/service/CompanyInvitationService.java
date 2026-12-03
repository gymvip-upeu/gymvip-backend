package com.gymvip.service;

import com.gymvip.exception.CompanyOnboardingException;
import com.gymvip.exception.ConflictException;
import com.gymvip.repository.CompanyInvitationRepository;
import com.gymvip.security.AccountPasswordPolicy;
import com.gymvip.service.MemberAccessService.SecurityEmail;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

@Service
public class CompanyInvitationService {
    public static final String TEMPLATE = "company_activation";
    private final CompanyInvitationRepository repository;
    private final PasswordEncoder encoder;
    private final ApplicationEventPublisher events;
    private final AuditService audit;
    private final URI activationUrl;
    private final SecureRandom random = new SecureRandom();

    public CompanyInvitationService(CompanyInvitationRepository repository, PasswordEncoder encoder,
            ApplicationEventPublisher events, AuditService audit,
            @Value("${COMPANY_ACTIVATION_URL:${app.company.activation-url:}}") String activationUrl) {
        this.repository = repository;
        this.encoder = encoder;
        this.events = events;
        this.audit = audit;
        this.activationUrl = portal(activationUrl);
    }

    private static URI portal(String setting) {
        try {
            URI url = URI.create(setting.trim());
            boolean local = "localhost".equals(url.getHost()) || "127.0.0.1".equals(url.getHost());
            if (url.getHost() != null && ("https".equals(url.getScheme()) || local && "http".equals(url.getScheme()))
                    && "/activar-empresa".equals(url.getRawPath()) && url.getRawUserInfo() == null
                    && url.getRawFragment() == null && url.getRawQuery() == null) return url;
        } catch (IllegalArgumentException ignored) { /* Report the unsent invitation through its delivery state. */ }
        return null;
    }

    @Transactional
    public String send(UUID requestId, String actor, boolean resend) {
        var pending = repository.pending(requestId);
        if (pending.isEmpty()) {
            if (resend) throw new ConflictException("La empresa no tiene una cuenta pendiente de activar.");
            return "NOT_REQUIRED";
        }
        var row = pending.get();
        if (row.previous() != null && (!resend || ("PENDING".equals(row.previous()) && row.recent()))) return row.previous();
        UUID id = UUID.randomUUID();
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        String status = activationUrl == null ? "FAILED" : "PENDING";
        repository.issue(id,requestId,row.account(),hash(token),actor,status);
        if (activationUrl != null) events.publishEvent(new SecurityEmail(id, row.email(), "Activa tu empresa en GYM VIP", TEMPLATE,
                Map.of("link", activationUrl + "#token=" + token, "idempotencyKey", "company-access-" + id)));
        audit.recordEvent(actor, resend ? "RESEND_COMPANY_INVITATION" : "SEND_COMPANY_INVITATION",
                "OrganizationRequest", requestId.toString(), status);
        return status;
    }

    @Transactional
    public void activate(String token, String password, boolean consent, String version) {
        AccountPasswordPolicy.validate(password);
        var row = repository.activation(hash(token)).orElseThrow(() -> new CompanyOnboardingException(HttpStatus.CONFLICT,
                "INVITATION_INVALID_OR_EXPIRED","La invitación venció, ya fue utilizada o no es válida."));
        if (row.consentNeeded()) {
            if (!consent || version == null || version.isBlank()) throw new CompanyOnboardingException(HttpStatus.BAD_REQUEST,
                    "LEGAL_ACCEPTANCE_REQUIRED","Acepta los términos vigentes para activar tu empresa.");
            if (!repository.currentTerms(version)) throw new CompanyOnboardingException(HttpStatus.CONFLICT,
                    "LEGAL_VERSION_OUTDATED","Consulta y acepta la versión vigente de los términos.");
        }
        repository.activate(row, encoder.encode(password), version);
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 no disponible.", e);
        }
    }
}
