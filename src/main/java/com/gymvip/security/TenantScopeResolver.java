package com.gymvip.security;

import com.gymvip.entity.Account;
import com.gymvip.entity.BranchEntity;
import com.gymvip.repository.BranchRepository;
import com.gymvip.repository.AccountRepository;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Resuelve y aplica aislamiento multi-empresa y multi-sede en operaciones de backend (TEC-11).
 */
@Component
public class TenantScopeResolver {

    public static final UUID DEFAULT_ORG_ID = UUID.fromString("11111111-1111-4111-8111-111111111111");
    public static final UUID DEFAULT_BRANCH_ID = UUID.fromString("22222222-2222-4222-8222-222222222221");

    private final AccountRepository accountRepository;
    private final BranchRepository branchRepository;

    public TenantScopeResolver(AccountRepository accountRepository, BranchRepository branchRepository) {
        this.accountRepository = accountRepository;
        this.branchRepository = branchRepository;
    }

    public Account resolveActor(Authentication authentication) {
        if (authentication == null || authentication.getName() == null) {
            throw new AccessDeniedException("Sesión no autenticada.");
        }
        return resolveActorByEmail(authentication.getName());
    }

    public Account resolveActorByEmail(String email) {
        return accountRepository.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new AccessDeniedException("Cuenta operativa no localizada."));
    }

    public boolean isGlobalPlatformRole(Account actor) {
        if (actor == null || actor.getRoles() == null) return false;
        Set<String> roles = actor.getRoles();
        return roles.contains("SUPER_ADMIN");
    }

    public boolean isCompanyWideRole(Account actor) {
        if (isGlobalPlatformRole(actor)) return true;
        if (actor == null || actor.getRoles() == null) return false;
        Set<String> roles = actor.getRoles();
        return roles.contains("ADMIN")
                || roles.contains("ADMIN_EMPRESA")
                || roles.contains("GERENTE_GENERAL")
                || roles.contains("GERENTE")
                || roles.contains("AUDITOR_EMPRESA")
                || roles.contains("AUDITOR")
                || roles.contains("CONTADOR")
                || roles.contains("RECURSOS_HUMANOS");
    }

    public UUID effectiveOrganizationId(Account actor, UUID requestedOrgId) {
        if (actor == null) throw StaffAccessPolicy.denied();
        if (isGlobalPlatformRole(actor)) {
            // A platform selection is independent of the account's personal venue.
            if (requestedOrgId != null) return requestedOrgId;
            if (actor.getOrganizationId() != null) return actor.getOrganizationId();
        }
        UUID actorOrg = actor.getOrganizationId();
        UUID assignedBranch=actor.getPrimaryBranchId();
        if(actorOrg==null && assignedBranch==null && isMember(actor))assignedBranch=registeredMemberBranch(actor);
        if (assignedBranch != null) {
            BranchEntity primary = branchRepository.findById(assignedBranch)
                    .filter(branch -> branch.getOrganizationId() != null)
                    .orElseThrow(StaffAccessPolicy::denied);
            if (actorOrg == null && !"ACTIVO".equalsIgnoreCase(primary.getStatus())) throw StaffAccessPolicy.denied();
            if (actorOrg != null && !actorOrg.equals(primary.getOrganizationId())) throw StaffAccessPolicy.denied();
            actorOrg = primary.getOrganizationId();
        }
        // Missing legacy fields do not grant the historical default company.
        if (actorOrg == null) throw StaffAccessPolicy.denied();
        if (requestedOrgId != null && !Objects.equals(requestedOrgId, actorOrg)) {
            throw new AccessDeniedException("Acceso denegado: no puedes consultar ni modificar datos de otra empresa.");
        }
        return actorOrg;
    }

    public UUID staffOrganization(Account account) {
        return effectiveOrganizationId(account,null);
    }

    public record OperationalScope(UUID organizationId, UUID branchId) {
        public Object[] parameters(Object... remaining) {
            Object[] values = new Object[remaining.length + 3];
            values[0] = organizationId;
            values[1] = branchId;
            values[2] = branchId;
            System.arraycopy(remaining, 0, values, 3, remaining.length);
            return values;
        }
    }

    public OperationalScope operationalScope(Authentication auth, UUID requestedOrg, UUID requestedBranch) {
        return operationalScopeForActor(resolveActor(auth), requestedOrg, requestedBranch);
    }

    public OperationalScope operationalScopeForActor(Account actor, UUID requestedOrg, UUID requestedBranch) {
        if (isGlobalPlatformRole(actor) && requestedOrg == null) {
            throw new IllegalArgumentException("Selecciona una empresa para consultar su operación.");
        }
        UUID org = effectiveOrganizationId(actor, requestedOrg);
        UUID branch = isCompanyWideRole(actor) ? requestedBranch : effectiveBranchId(actor, requestedBranch);
        if (branch != null) {
            branchRepository.findById(branch)
                    .filter(b -> org.equals(b.getOrganizationId()) && "ACTIVO".equals(b.getStatus()))
                    .orElseThrow(StaffAccessPolicy::denied);
        }
        return new OperationalScope(org, branch);
    }

    public UUID effectiveBranchId(Account actor, UUID requestedBranchId) {
        if (isGlobalPlatformRole(actor) && requestedBranchId != null) {
            return branchRepository.findById(requestedBranchId)
                    .filter(branch -> branch.getOrganizationId() != null && "ACTIVO".equalsIgnoreCase(branch.getStatus()))
                    .map(branch -> requestedBranchId).orElseThrow(StaffAccessPolicy::denied);
        }
        UUID organizationId = effectiveOrganizationId(actor, null);
        UUID primary = actor.getPrimaryBranchId();

        UUID branch = requestedBranchId != null ? requestedBranchId : primary;
        if (branch == null && isCompanyWideRole(actor)) {
            branch = branchRepository.findByOrganizationIdOrderByNameAsc(organizationId).stream()
                    .filter(candidate -> "ACTIVO".equalsIgnoreCase(candidate.getStatus()))
                    .map(BranchEntity::getId).findFirst().orElse(null);
        }
        if (branch == null || (!isCompanyWideRole(actor) && !Objects.equals(branch, primary))) {
            throw new AccessDeniedException("Acceso denegado: operación restringida a tu sede asignada.");
        }
        BranchEntity assigned = branchRepository.findById(branch)
                .orElseThrow(() -> new AccessDeniedException("Sede operativa no asignada."));
        if (!"ACTIVO".equalsIgnoreCase(assigned.getStatus())
                || (!isGlobalPlatformRole(actor) && !organizationId.equals(assigned.getOrganizationId()))) {
            throw new AccessDeniedException("Acceso denegado: la sede pertenece a otra empresa.");
        }
        return branch;
    }
    public UUID memberBranch(Account actor, UUID registeredBranch) {
        if(isMember(actor) && registeredBranch!=null)return memberScope(actor,registeredBranch).branchId();
        UUID effective = registeredBranch == null ? actor.getPrimaryBranchId() : registeredBranch;
        if(effective==null)return null;
        UUID organization = effectiveOrganizationId(actor, null);
        return branchRepository.findById(effective)
                .filter(branch -> organization.equals(branch.getOrganizationId()) && "ACTIVO".equalsIgnoreCase(branch.getStatus()))
                .map(BranchEntity::getId).orElse(null);
    }

    private boolean isMember(Account actor){
        return actor!=null && actor.getRoles()!=null && !actor.getRoles().isEmpty()
                && actor.getRoles().stream().allMatch("CLIENTE"::equals);
    }
    private UUID registeredMemberBranch(Account actor){
        if(!isMember(actor)||actor.getId()==null||actor.getEmail()==null)throw StaffAccessPolicy.denied();
        var branches=accountRepository.findActiveRegisteredMemberBranches(actor.getId(),actor.getEmail());
        if(branches.size()!=1)throw StaffAccessPolicy.denied();
        return branches.getFirst();
    }
    public OperationalScope memberScope(Account actor,UUID registeredBranch){
        return memberScope(actor,registeredBranch,null,null);
    }
    public OperationalScope memberScope(Account actor,UUID registeredBranch,UUID requestedOrganization,UUID requestedBranch){
        UUID owned=registeredMemberBranch(actor);
        if(!owned.equals(registeredBranch))throw StaffAccessPolicy.denied();
        BranchEntity branch=branchRepository.findById(owned)
                .filter(b->b.getOrganizationId()!=null&&"ACTIVO".equalsIgnoreCase(b.getStatus())).orElseThrow(StaffAccessPolicy::denied);
        if(!branch.getOrganizationId().equals(effectiveOrganizationId(actor,null)))throw StaffAccessPolicy.denied();
        if(requestedOrganization!=null&&!requestedOrganization.equals(branch.getOrganizationId())
                ||requestedBranch!=null&&!requestedBranch.equals(owned))throw StaffAccessPolicy.denied();
        return new OperationalScope(branch.getOrganizationId(),owned);
    }

}
