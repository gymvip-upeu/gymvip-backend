package com.gymvip.service;

import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.repository.MembershipClientScopeRepository;
import com.gymvip.security.StaffAccessPolicy;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import java.util.UUID;

/** Authorizes the same client owner for quotes, sales and membership history. */
@Service
public class MembershipClientScopeService {
    private final MembershipClientScopeRepository clients;
    private final TenantScopeResolver scopes;

    public MembershipClientScopeService(MembershipClientScopeRepository clients, TenantScopeResolver scopes) {
        this.clients = clients;
        this.scopes = scopes;
    }

    public void requireClient(UUID clientId, Authentication authentication) {
        var target = clients.find(clientId, TenantScopeResolver.DEFAULT_ORG_ID)
                .orElseThrow(() -> new ResourceNotFoundException("Cliente no encontrado."));
        var actor = scopes.resolveActor(authentication);
        scopes.effectiveOrganizationId(actor, target.organizationId());
        if (!scopes.isCompanyWideRole(actor)) {
            UUID branch = target.branchId();
            if (branch == null && TenantScopeResolver.DEFAULT_ORG_ID.equals(target.organizationId())) {
                branch = TenantScopeResolver.DEFAULT_BRANCH_ID;
            }
            if (branch == null) throw StaffAccessPolicy.denied();
            scopes.effectiveBranchId(actor, branch);
        }
    }
}
