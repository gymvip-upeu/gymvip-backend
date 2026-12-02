package com.gymvip.security;

import com.gymvip.entity.Account;
import com.gymvip.security.PermissionCatalog;
import com.gymvip.security.StaffAccessPolicy;
import java.util.Objects;
import java.util.UUID;

public final class CredentialDelegationPolicy {
    private CredentialDelegationPolicy() {}
    public static boolean allowed(Account actor,Account target) {
        return allowed(actor,target,actor==null?null:actor.getOrganizationId(),target==null?null:target.getOrganizationId());
    }
    /** Scope values must come from the authoritative tenant resolver, never a default company. */
    public static boolean allowed(Account actor,Account target,UUID actorOrganization,UUID targetOrganization) {
        if(actor==null || target==null || Objects.equals(actor.getId(),target.getId()) || target.getRoles().isEmpty()) return false;
        if(!"ACTIVO".equals(actor.getStatus()) || actor.isMustChangePassword() || !"ACTIVO".equals(target.getStatus())) return false;
        if(target.getRoles().stream().map(PermissionCatalog::canonicalRole).anyMatch(r->r.equals("SUPER_ADMIN") || r.equals("SOPORTE_PLATAFORMA"))) return false;
        if(target.getRoles().stream().allMatch(r->PermissionCatalog.canonicalRole(r).equals("CLIENTE")))
            return PermissionCatalog.hasPermission(actor.getRoles(),"members.update");
        if(!StaffAccessPolicy.hasRole(actor,"SUPER_ADMIN") && (actorOrganization==null
                || targetOrganization==null || !actorOrganization.equals(targetOrganization))) return false;
        return target.getRoles().stream().map(PermissionCatalog::canonicalRole).allMatch(r->StaffAccessPolicy.canDelegate(actor,r));
    }
}
