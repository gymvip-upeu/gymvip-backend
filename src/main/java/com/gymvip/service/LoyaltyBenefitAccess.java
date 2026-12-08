package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.security.PermissionCatalog;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import java.util.*;
import java.util.stream.Collectors;

@Component
public class LoyaltyBenefitAccess {
    public record Scope(Account actor,UUID organization,UUID branch,UUID client,boolean configure,boolean manage) {}
    private static final Set<String> READ=Set.of("SUPER_ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION","CAJERO","AUDITOR_EMPRESA");
    private final TenantScopeResolver tenants;private final MemberWorkspaceService members;private final JdbcTemplate jdbc;
    public LoyaltyBenefitAccess(TenantScopeResolver tenants,MemberWorkspaceService members,JdbcTemplate jdbc){this.tenants=tenants;this.members=members;this.jdbc=jdbc;}
    public Scope staff(Authentication auth,UUID org,UUID branch){
        var actor=tenants.resolveActor(auth);var roles=actor.getRoles().stream().map(PermissionCatalog::canonicalRole).collect(Collectors.toSet());
        if(Collections.disjoint(roles,READ)||roles.contains("SOPORTE_PLATAFORMA")||!OrderFinanceScope.has(auth,"members.read"))throw new AccessDeniedException("Tu cuenta no permite consultar beneficios.");
        if(branch==null||roles.contains("SUPER_ADMIN")&&org==null)throw new IllegalArgumentException("Selecciona empresa y sede.");
        var scope=tenants.operationalScopeForActor(actor,org,branch);
        if(!branch.equals(scope.branchId())||org!=null&&!org.equals(scope.organizationId()))throw new AccessDeniedException("El ámbito no coincide con tu cuenta.");
        boolean manage=!roles.contains("SUPER_ADMIN")&&!Collections.disjoint(roles,Set.of("ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION","CAJERO"))&&OrderFinanceScope.has(auth,"members.update")&&(!roles.contains("GERENTE_SEDE")||branch.equals(actor.getPrimaryBranchId()));
        return new Scope(actor,scope.organizationId(),branch,null,manage&&!Collections.disjoint(roles,Set.of("ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE"))&&OrderFinanceScope.has(auth,"communications.configure"),manage);
    }
    public Scope own(Authentication auth){
        var actor=tenants.resolveActor(auth);
        if(actor.getRoles()==null||actor.getRoles().isEmpty()||actor.getRoles().stream().anyMatch(r->!"CLIENTE".equals(r))||members.mustChange(auth.getName()))throw new AccessDeniedException("Activa tu acceso de socio para consultar beneficios.");
        UUID client=members.ownClient(auth.getName()),branch=members.registeredBranch(client);var scope=tenants.memberScope(actor,branch);
        var result=new Scope(actor,scope.organizationId(),branch,client,false,false);lockClient(result,client,false,false);
        if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM loyalty_enrollment_events WHERE client_id=? AND organization_id<>? UNION ALL SELECT 1 FROM loyalty_benefit_requests WHERE client_id=? AND organization_id<>?)",Boolean.class,client,scope.organizationId(),client,scope.organizationId())))throw new AccessDeniedException("El historial de puntos entre empresas requiere conciliación del responsable antes de usar beneficios.");
        return result;
    }
    public void lockClient(Scope scope,UUID client,boolean lock,boolean inactive){
        var rows=jdbc.queryForList("SELECT c.id FROM clients c JOIN branches b ON b.id=c.branch_id WHERE c.id=? AND c.branch_id=? AND b.organization_id=?"+(inactive?"":" AND c.status='ACTIVO'")+(scope.client()!=null?" AND c.account_id=?":"")+(lock?" FOR UPDATE OF c":""),scope.client()!=null?new Object[]{client,scope.branch(),scope.organization(),scope.actor().getId()}:new Object[]{client,scope.branch(),scope.organization()});
        if(rows.isEmpty())throw new AccessDeniedException("La ficha no está disponible en esta cuenta y sede.");
        if(scope.client()!=null&&Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM client_changes WHERE client_id=? AND field_name='status' AND new_value LIKE 'INACTIVO!_EXPEDIENTE!_%' ESCAPE '!')",Boolean.class,client)))throw new AccessDeniedException("Los beneficios están suspendidos por una solicitud de privacidad. Consulta al responsable.");
    }
}
