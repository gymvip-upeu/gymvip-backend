package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.security.PermissionCatalog;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.stereotype.Component;
import java.util.*;
import java.util.stream.Collectors;

/** Live role and scope policy; platform support is never a gym event recipient. */
@Component
public class LoyaltyBenefitAudience {
    private final TenantScopeResolver tenants;
    public LoyaltyBenefitAudience(TenantScopeResolver tenants){this.tenants=tenants;}
    public Set<String> roles(Account account){return account.getRoles().stream().map(PermissionCatalog::canonicalRole).collect(Collectors.toSet());}
    public boolean active(Account a){return "ACTIVO".equals(a.getStatus())&&!a.isMustChangePassword()&&!a.isDirectoryOnly();}
    public boolean excluded(Account a){return !active(a)||!Collections.disjoint(roles(a),Set.of("SUPER_ADMIN","SOPORTE_PLATAFORMA"));}
    public boolean member(Account a){return !excluded(a)&&roles(a).equals(Set.of("CLIENTE"));}
    public boolean operations(Account a){return !excluded(a)&&!roles(a).contains("CLIENTE")&&!Collections.disjoint(roles(a),Set.of("ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION","CAJERO"))&&PermissionCatalog.hasPermission(a.getRoles(),"members.read")&&PermissionCatalog.hasPermission(a.getRoles(),"members.update");}
    public boolean assigned(Account a){return !excluded(a)&&!roles(a).contains("CLIENTE")&&(operations(a)||!Collections.disjoint(roles(a),Set.of("ENTRENADOR","ENTRENADOR_JEFE"))&&PermissionCatalog.hasPermission(a.getRoles(),"training.classes.notifications"));}
    public boolean inScope(Account a,UUID org,UUID branch,boolean primaryOnly){
        try {var s=tenants.operationalScopeForActor(a,org,branch);return org.equals(s.organizationId())&&branch.equals(s.branchId())&&(!(primaryOnly||roles(a).contains("GERENTE_SEDE"))||branch.equals(a.getPrimaryBranchId()));}
        catch(org.springframework.security.access.AccessDeniedException|IllegalArgumentException ignored){return false;}
    }
}
