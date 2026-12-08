package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.security.PermissionCatalog;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import java.util.*;
import java.util.stream.Collectors;

/** Server-authoritative finance scope. A platform selection never grants counter privileges. */
@Component
public class OrderFinanceScope {
    private static final Set<String> READ=Set.of("SUPER_ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION","CAJERO","AUDITOR_EMPRESA","CONTADOR");
    private static final Set<String> MANAGE=Set.of("ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE");
    private final TenantScopeResolver tenants;private final boolean enabled;
    public OrderFinanceScope(TenantScopeResolver tenants,@Value("${GYMVIP_POS_SANDBOX_ENABLED:false}") boolean enabled){this.tenants=tenants;this.enabled=enabled;}
    public record Access(Account actor,TenantScopeResolver.OperationalScope scope,boolean canRefund) {}
    public Access read(Authentication auth,UUID organization,UUID branch){
        var actor=tenants.resolveActor(auth);var roles=actor.getRoles().stream().map(PermissionCatalog::canonicalRole).collect(Collectors.toSet());
        if(Collections.disjoint(roles,READ) || roles.contains("SOPORTE_PLATAFORMA") || !has(auth,"payments.read"))throw new AccessDeniedException("No tienes acceso a estos datos financieros.");
        if(branch==null || roles.contains("SUPER_ADMIN") && organization==null)throw new IllegalArgumentException("Selecciona empresa y sede para consultar finanzas.");
        var scope=tenants.operationalScopeForActor(actor,organization,branch);
        if(!branch.equals(scope.branchId()) || organization!=null && !organization.equals(scope.organizationId()))throw new AccessDeniedException("El ámbito financiero no coincide con tu cuenta.");
        boolean canRefund=enabled && !roles.contains("SUPER_ADMIN") && !Collections.disjoint(roles,MANAGE) && has(auth,"payments.refund") && has(auth,"orders.dispatch")
                && (!roles.contains("GERENTE_SEDE") || branch.equals(actor.getPrimaryBranchId()));
        return new Access(actor,scope,canRefund);
    }
    public Access refund(Authentication auth,UUID organization,UUID branch){var access=read(auth,organization,branch);if(!access.canRefund())throw new AccessDeniedException("Solo un gerente autorizado puede registrar devoluciones de prueba.");return access;}
    public Access report(Authentication auth,UUID organization,UUID branch,boolean export){var access=read(auth,organization,branch);if(!has(auth,"reports.read") || export && !has(auth,"reports.export"))throw new AccessDeniedException("No tienes permiso para este reporte o su exportación.");return access;}
    public static boolean has(Authentication auth,String permission){return auth.getAuthorities().stream().anyMatch(a->a.getAuthority().equals(permission));}
}
