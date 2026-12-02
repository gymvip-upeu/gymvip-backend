package com.gymvip.service;

import com.gymvip.security.CredentialDelegationPolicy;

import com.gymvip.dto.PasswordResetResponse;
import com.gymvip.service.AuditService;
import com.gymvip.repository.AccountRepository;
import com.gymvip.security.PermissionCatalog;
import com.gymvip.security.StaffAccessPolicy;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import java.util.UUID;

@Service
public class DelegatedRecoveryService {
    private final AccountRepository accounts; private final TenantScopeResolver scopes;
    private final PasswordEncoder passwords; private final PasswordResetService recovery;
    private final AuditService audit; private final JdbcTemplate jdbc;
    public DelegatedRecoveryService(AccountRepository accounts,TenantScopeResolver scopes,PasswordEncoder passwords,
            PasswordResetService recovery,AuditService audit,JdbcTemplate jdbc) {
        this.accounts=accounts;this.scopes=scopes;this.passwords=passwords;this.recovery=recovery;this.audit=audit;this.jdbc=jdbc;
    }
    public PasswordResetResponse requestMember(String actorEmail,UUID client,UUID organization,UUID branch,String password,String reason) {
        var actor=StaffAccessPolicy.actor(accounts,actorEmail);
        var selected=scopes.operationalScopeForActor(actor,organization,branch);
        var rows=jdbc.queryForList("SELECT c.account_id FROM clients c JOIN branches b ON b.id=c.branch_id WHERE c.id=? AND b.organization_id=? AND (?::uuid IS NULL OR b.id=?)",client,selected.organizationId(),selected.branchId(),selected.branchId());
        if(rows.isEmpty() || rows.getFirst().get("account_id")==null) throw StaffAccessPolicy.denied();
        return request(actorEmail,(UUID)rows.getFirst().get("account_id"),selected.organizationId(),selected.branchId(),password,reason);
    }
    public PasswordResetResponse request(String actorEmail,UUID id,UUID organization,UUID branch,String password,String reason) {
        var actor=StaffAccessPolicy.actor(accounts,actorEmail);
        if(password==null || !passwords.matches(password,actor.getPasswordHash())) throw StaffAccessPolicy.denied();
        if(reason==null || reason.strip().length()<8 || reason.length()>800) throw new IllegalArgumentException("Explica el motivo de la recuperación (8 a 800 caracteres).");
        var target=accounts.findById(id).orElseThrow(StaffAccessPolicy::denied);
        var selected=scopes.operationalScopeForActor(actor,organization,branch);
        boolean member=target.getRoles().stream().allMatch(r->PermissionCatalog.canonicalRole(r).equals("CLIENTE"));
        UUID targetOrganization=member?selected.organizationId():scopes.effectiveOrganizationId(target,null);
        if(!CredentialDelegationPolicy.allowed(actor,target,selected.organizationId(),targetOrganization)) throw StaffAccessPolicy.denied();
        if(member) {
            if(!Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM clients c JOIN branches b ON b.id=c.branch_id
                WHERE c.account_id=? AND c.status='ACTIVO' AND b.organization_id=? AND (?::uuid IS NULL OR b.id=?))
                """,Boolean.class,id,selected.organizationId(),selected.branchId(),selected.branchId()))) throw StaffAccessPolicy.denied();
        } else if(!selected.organizationId().equals(targetOrganization)
                || selected.branchId()!=null && !selected.branchId().equals(scopes.effectiveBranchId(target,null))) throw StaffAccessPolicy.denied();
        recovery.requestOwnReset(target.getEmail(),"delegated-"+actor.getId());
        audit.recordEvent(actorEmail,"DELEGATED_ACCESS_RECOVERY","Account",id.toString(),"Enlace de recuperación solicitado. Motivo: "+reason.strip());
        return new PasswordResetResponse("Enviamos un enlace de un solo uso al correo de la persona. Su contraseña actual no se muestra ni se comparte.");
    }
}
