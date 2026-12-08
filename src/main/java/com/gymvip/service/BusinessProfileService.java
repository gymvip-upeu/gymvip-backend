package com.gymvip.service;

import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.model.BusinessProfile;
import com.gymvip.model.BusinessType;
import com.gymvip.repository.BusinessProfileRepository;
import com.gymvip.security.PermissionCatalog;
import com.gymvip.security.StaffAccessPolicy;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class BusinessProfileService {
    private static final Set<String> WRITE_ROLES = Set.of("SUPER_ADMIN", "ADMIN_EMPRESA", "GERENTE_GENERAL");
    private static final Set<String> READ_ROLES = Set.of("SUPER_ADMIN", "ADMIN_EMPRESA", "GERENTE_GENERAL", "GERENTE_SEDE", "AUDITOR_EMPRESA");
    private final TenantScopeResolver scopes;
    private final BusinessProfileRepository profiles;
    private final AuditService audit;

    public BusinessProfileService(TenantScopeResolver scopes, BusinessProfileRepository profiles, AuditService audit) {
        this.scopes = scopes;
        this.profiles = profiles;
        this.audit = audit;
    }

    public BusinessProfile read(Authentication auth, UUID requestedOrganization) {
        UUID organization = authorize(auth, requestedOrganization, false);
        return profiles.find(organization).orElseGet(() -> BusinessProfile.unconfigured(organization));
    }

    @Transactional
    public BusinessProfile save(Authentication auth, UUID requestedOrganization, BusinessType primary,
                                List<BusinessType> disciplines, long expectedRevision) {
        UUID organization = authorize(auth, requestedOrganization, true);
        var selected = BusinessProfile.validate(primary, disciplines, expectedRevision);
        var actor = scopes.resolveActor(auth);
        if (!profiles.save(organization, primary, selected, expectedRevision, actor.getId())) {
            throw new ConflictException("La configuración cambió. Actualiza antes de guardar de nuevo.");
        }
        audit.recordEvent(actor.getEmail(), "UPDATE_BUSINESS_PROFILE", "Organization", organization.toString(),
                "Tipo=" + primary.name() + "; actividades=" + selected + "; revisión=" + (expectedRevision + 1));
        return profiles.find(organization).orElseThrow();
    }

    private UUID authorize(Authentication auth, UUID requestedOrganization, boolean write) {
        var actor = scopes.resolveActor(auth);
        Set<String> allowed = write ? WRITE_ROLES : READ_ROLES;
        if (actor.getRoles() == null || actor.getRoles().stream().map(PermissionCatalog::canonicalRole).noneMatch(allowed::contains)) {
            throw StaffAccessPolicy.denied();
        }
        if (scopes.isGlobalPlatformRole(actor) && requestedOrganization == null) {
            throw new IllegalArgumentException("Selecciona una empresa para configurar sus actividades.");
        }
        UUID organization = scopes.effectiveOrganizationId(actor, requestedOrganization);
        if (!profiles.organizationExists(organization)) throw new ResourceNotFoundException("Empresa no encontrada.");
        return organization;
    }
}
