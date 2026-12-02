package com.gymvip.security;

import com.gymvip.exception.ResourceNotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import java.util.UUID;

/** Shared guard for legacy member actions; callers keep its row lock through their transaction. */
@Component
public class MemberOperationScopeGuard {
    private final JdbcTemplate jdbc;
    private final TenantScopeResolver tenants;
    public MemberOperationScopeGuard(JdbcTemplate jdbc,TenantScopeResolver tenants){this.jdbc=jdbc;this.tenants=tenants;}
    public TenantScopeResolver.OperationalScope scope(Authentication auth,UUID organization,UUID branch){
        return tenants.operationalScopeForActor(tenants.resolveActor(auth),organization,branch);
    }
    public UUID registrationBranch(Authentication auth,TenantScopeResolver.OperationalScope scope){
        if(scope.branchId()!=null)return scope.branchId();
        var actor=tenants.resolveActor(auth);
        if(tenants.isGlobalPlatformRole(actor))throw new IllegalArgumentException("Selecciona la sede de alta.");
        return tenants.effectiveBranchId(actor,null);
    }
    public void requireClient(UUID client,TenantScopeResolver.OperationalScope scope,boolean write){
        if(!write){
            require("SELECT c.id FROM clients c JOIN branches b ON b.id=c.branch_id WHERE c.id=?",client,scope," FOR SHARE OF c");return;
        }
        if(scope==null||scope.organizationId()==null)throw new IllegalArgumentException("Selecciona una empresa para consultar su operación.");
        String scoped=" AND b.organization_id=? AND (CAST(? AS uuid) IS NULL OR b.id=?)";
        var account=jdbc.query("SELECT a.id FROM clients c JOIN branches b ON b.id=c.branch_id JOIN accounts a ON a.id=c.account_id WHERE c.id=?"+scoped+" FOR UPDATE OF a",
                (r,n)->r.getObject(1,UUID.class),client,scope.organizationId(),scope.branchId(),scope.branchId());
        UUID binding=account.isEmpty()?null:account.getFirst();
        // No nullable outer join is locked. A concurrent rebind must fail closed,
        // rather than lock and operate on a different account after waiting.
        var matches=jdbc.query("SELECT c.id FROM clients c JOIN branches b ON b.id=c.branch_id WHERE c.id=?"+scoped
                +" AND c.account_id IS NOT DISTINCT FROM CAST(? AS uuid) FOR UPDATE OF c",
                (r,n)->r.getObject(1,UUID.class),client,scope.organizationId(),scope.branchId(),scope.branchId(),binding);
        if(matches.size()!=1)throw new ResourceNotFoundException("Registro no disponible en el ámbito seleccionado.");
    }
    public void requireInvitation(UUID invitation,TenantScopeResolver.OperationalScope scope,boolean write){
        String lookup="SELECT c.id FROM clients c JOIN branches b ON b.id=c.branch_id JOIN member_access_invitations i ON i.account_id=c.account_id JOIN accounts a ON a.id=i.account_id WHERE i.id=?";
        // Activation locks the account before updating the client. Follow that order
        // and revalidate the complete ownership join after acquiring its lock.
        require(lookup,invitation,scope,write?" FOR UPDATE OF a":" FOR SHARE OF a");
        require(lookup,invitation,scope,write?" FOR UPDATE OF c":" FOR SHARE OF c");
    }
    private void require(String prefix,UUID id,TenantScopeResolver.OperationalScope scope,String lock){
        if(scope==null||scope.organizationId()==null)throw new IllegalArgumentException("Selecciona una empresa para consultar su operación.");
        var matches=jdbc.query(prefix+" AND b.organization_id=? AND (CAST(? AS uuid) IS NULL OR b.id=?)"+lock,
                (r,n)->r.getObject(1,UUID.class),id,scope.organizationId(),scope.branchId(),scope.branchId());
        if(matches.size()!=1)throw new ResourceNotFoundException("Registro no disponible en el ámbito seleccionado.");
    }
}
