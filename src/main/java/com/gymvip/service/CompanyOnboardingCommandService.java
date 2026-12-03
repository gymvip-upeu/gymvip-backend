package com.gymvip.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.dto.CompanyOnboarding.Approval;
import com.gymvip.dto.CompanyOnboarding.Direct;
import com.gymvip.entity.Account;
import com.gymvip.exception.CompanyOnboardingException;
import com.gymvip.exception.ConflictException;
import com.gymvip.integration.ApiPeruDevRucClient;
import com.gymvip.integration.ApiPeruDevRucClient.Lookup;
import com.gymvip.repository.CompanyOnboardingRepository;
import com.gymvip.repository.SaasPlatformRepository;
import com.gymvip.security.StaffAccessPolicy;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.*;
import java.util.*;

@Service
public class CompanyOnboardingCommandService {
    private final TenantScopeResolver scope;
    private final CompanyOnboardingRepository repository;
    private final SaasPlatformRepository platform;
    private final CompanyInvitationService invitations;
    private final CompanyRucLookupService lookup;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public CompanyOnboardingCommandService(TenantScopeResolver scope, CompanyOnboardingRepository repository,
            SaasPlatformRepository platform, CompanyInvitationService invitations, CompanyRucLookupService lookup,
            ObjectMapper json, PlatformTransactionManager manager, Clock clock) {
        this.scope = scope;
        this.repository = repository;
        this.platform = platform;
        this.invitations = invitations;
        this.lookup = lookup;
        this.json = json;
        this.transaction = new TransactionTemplate(manager);
        this.clock = clock;
    }

    private Account operator(String email) {
        Account actor = scope.resolveActorByEmail(email);
        if (!actor.getRoles().contains("SUPER_ADMIN") || !"ACTIVO".equals(actor.getStatus()) || actor.isMustChangePassword())
            throw StaffAccessPolicy.denied();
        return actor;
    }

    public record ApprovedCase(UUID actor,String ruc,String contactEmail,UUID organization,boolean ready) {
        @Override public String toString() { return "ApprovedCase[company onboarding]"; }
    }

    public UUID authorizeImportOperator(String email) { return operator(email).getId(); }

    public ApprovedCase authorizeImportLink(String email,UUID requestId) {
        var actor = operator(email);
        var approved = repository.approvedIdentity(requestId).orElseThrow(() ->
                new ConflictException("Selecciona un expediente empresarial aprobado con autorización del contacto."));
        return new ApprovedCase(actor.getId(),approved.ruc(),approved.email(),approved.organization(),approved.ready());
    }

    public record Result(boolean created, Map<String,Object> body) {}

    @Transactional
    public Map<String,Object> approveLegacy(String email, UUID id, boolean trial) {
        operator(email);
        platform.approveAndProvisionCompanyRequest(id,email,trial);
        invitations.send(id,email,false);
        return repository.result(id);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Result approve(String email, UUID id, boolean trial, Approval input) {
        return execute(email, id, trial, input.requestId(), input.contactAuthorized(), null);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Result create(String email, Direct input) {
        return execute(email, null, !Boolean.FALSE.equals(input.startTrial()), input.requestId(),
                input.contactAuthorized(), input);
    }

    private Result execute(String email, UUID target, boolean trial, UUID key, boolean authorized, Direct direct) {
        UUID actor = operator(email).getId();
        String type = direct == null ? "APPROVE" : "CREATE";
        String hash = fingerprint(direct == null ? List.of(target, trial, authorized) : direct);
        var prior = replay(actor, type, key, hash);
        if (prior.isPresent()) return prior.get();
        if (!authorized) throw new CompanyOnboardingException(HttpStatus.BAD_REQUEST, "CONTACT_AUTHORIZATION_REQUIRED",
                "Debes autorizar expresamente al contacto que administrará la empresa.");

        var initial = target == null ? null : repository.request(target, false);
        String ruc = direct == null ? initial.ruc() : direct.ruc();
        if (!ApiPeruDevRucClient.validRuc(ruc)) throw new CompanyOnboardingException(HttpStatus.BAD_REQUEST,
                "INVALID_RUC", "Revisa los once dígitos y el dígito verificador del RUC.");
        // Bind the UUID before remote work, including attempts interrupted by a provider failure.
        repository.reserve(actor,type,key,hash);
        var claimed = replay(actor,type,key,hash);
        if (claimed.isPresent()) return claimed.get();
        // Fetch fiscal data before taking database locks. Already provisioned requests need no external call.
        Lookup fetched = initial != null && initial.organizationId() != null ? null :
                (target == null ? Optional.<Lookup>empty() : repository.recentProof(target, ruc)).orElseGet(() -> lookup.lookup(ruc));

        return transaction.execute(ignored -> {
            if (!actor.equals(operator(email).getId())) throw StaffAccessPolicy.denied();
            repository.lock(actor, type, key);
            var existing = replay(actor, type, key, hash);
            if (existing.isPresent()) return existing.get();
            UUID id = target;
            var current = target == null ? null : repository.request(target, true);
            if (current == null || current.organizationId() == null) {
                if (current != null && (!current.ruc().equals(ruc) || !current.consent() ||
                        !Set.of("RECIBIDA", "EN_REVISION", "OBSERVADA").contains(current.status()))) {
                    throw new ConflictException("La solicitud cambió o no admite aprobación.");
                }
                var latest = target == null ? Optional.<Lookup>empty() : repository.recentProof(target, ruc);
                Lookup fiscal = latest.filter(p -> fetched == null || !p.checkedAt().isBefore(fetched.checkedAt())).orElse(fetched);
                eligible(fiscal);
                if (direct != null) id = repository.insertDirect(direct, fiscal, actor);
                repository.authorize(id, actor, email, fiscal, latest.isEmpty() || !fiscal.equals(latest.get()));
                platform.provisionAuthorizedRequest(id, email, trial);
                invitations.send(id, email, false);
            }
            repository.saveCommand(actor, type, key, hash, id);
            return new Result(true, repository.result(id));
        });
    }

    private Optional<Result> replay(UUID actor, String type, UUID key, String hash) {
        return repository.previous(actor,type,key).flatMap(command -> {
            if (!command.hash().equals(hash)) throw new CompanyOnboardingException(HttpStatus.CONFLICT,
                    "COMMAND_PAYLOAD_CONFLICT", "La clave ya se utilizó para otra operación.");
            return Optional.ofNullable(command.requestId()).map(id -> new Result(false,repository.result(id)));
        });
    }

    private void eligible(Lookup fiscal) {
        if (fiscal == null) throw new ConflictException("Actualiza la solicitud antes de continuar.");
        if (!fiscal.success()) throw new CompanyOnboardingException(ApiPeruDevRucClient.status(fiscal), fiscal.code(), fiscal.message());
        Instant now = clock.instant();
        if (!"ACTIVO".equals(fiscal.fiscalStatus()) || !"HABIDO".equals(fiscal.fiscalCondition()) ||
                fiscal.checkedAt().isAfter(now) || !fiscal.checkedAt().plus(Duration.ofHours(24)).isAfter(now))
            throw new CompanyOnboardingException(HttpStatus.CONFLICT, "FISCAL_NOT_ELIGIBLE",
                    "Para aprobar se requiere un RUC activo y habido con consulta vigente.");
    }

    private String fingerprint(Object input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(input)));
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("No se pudo identificar el comando.", e);
        }
    }
}
