package com.gymvip.features.auth.application;

import com.gymvip.entity.Account;
import com.gymvip.security.PermissionCatalog;
import com.gymvip.security.StaffAccessPolicy;
import java.util.Objects;

public final class CredentialDelegationPolicy {
    private CredentialDelegationPolicy() {}
    public static boolean allowed(Account actor,Account target) {
        if(actor==null || target==null || Objects.equals(actor.getId(),target.getId()) || target.getRoles().isEmpty()) return false;
        if(!"ACTIVO".equals(actor.getStatus()) || actor.isMustChangePassword() || !"ACTIVO".equals(target.getStatus())) return false;
        if(target.getRoles().stream().map(PermissionCatalog::canonicalRole).anyMatch(r->r.equals("SUPER_ADMIN") || r.equals("SOPORTE_PLATAFORMA"))) return false;
        if(target.getRoles().stream().allMatch(r->PermissionCatalog.canonicalRole(r).equals("CLIENTE")))
            return PermissionCatalog.hasPermission(actor.getRoles(),"members.update");
        if(!StaffAccessPolicy.hasRole(actor,"SUPER_ADMIN") && !StaffAccessPolicy.organization(actor).equals(StaffAccessPolicy.organization(target))) return false;
        return target.getRoles().stream().map(PermissionCatalog::canonicalRole).allMatch(r->StaffAccessPolicy.canDelegate(actor,r));
    }
}
