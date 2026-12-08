package com.gymvip.security;
import com.gymvip.security.TenantScopeResolver;
import com.gymvip.exception.ResourceNotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import java.util.*;
@Component
public class OrderScopeGuard {
    private final JdbcTemplate jdbc;
    private final TenantScopeResolver tenants;
    public OrderScopeGuard(JdbcTemplate jdbc,TenantScopeResolver tenants){this.jdbc=jdbc;this.tenants=tenants;}
    public TenantScopeResolver.OperationalScope scope(UUID organizationId,UUID branchId){return tenants.operationalScope(SecurityContextHolder.getContext().getAuthentication(),organizationId,branchId);}
    // Legacy scope follows the registered owner. Only default-company legacy
    // accounts may fall back to Central; foreign organizations never do.
    public static final String SCOPED_FROM="""
        FROM supplement_orders o JOIN clients c ON c.id=o.client_id
        LEFT JOIN accounts a ON a.id=o.account_id
        JOIN branches b ON b.id=COALESCE(o.branch_id,c.branch_id,a.primary_branch_id,
            CASE WHEN COALESCE(a.organization_id,'11111111-1111-4111-8111-111111111111'::uuid)
                ='11111111-1111-4111-8111-111111111111'::uuid
                THEN '22222222-2222-4222-8222-222222222221'::uuid END)
        WHERE b.organization_id=? AND (CAST(? AS uuid) IS NULL OR b.id=?)
        """;
    public List<UUID> ids(String status){return ids(status,null,null);}
    public List<UUID> ids(String status,UUID organizationId,UUID branchId){
        var s=scope(organizationId,branchId); var filter=status==null || status.isBlank() || status.trim().equalsIgnoreCase("TODOS")?null:status.trim().toUpperCase(Locale.ROOT);
        return jdbc.query("SELECT o.id "+SCOPED_FROM+" AND (CAST(? AS varchar) IS NULL OR o.order_status=?) ORDER BY o.created_at_utc DESC LIMIT 100",(r,n)->r.getObject(1,UUID.class),s.organizationId(),s.branchId(),s.branchId(),filter,filter);
    }
    public void requireOrder(UUID id){
        requireOrder(id,null,null);
    }
    public void requireOrder(UUID id,UUID organizationId,UUID branchId){
        var s=scope(organizationId,branchId);
        var count=jdbc.queryForObject("SELECT count(*) "+SCOPED_FROM+" AND o.id=?",Long.class,s.organizationId(),s.branchId(),s.branchId(),id);
        if(count==null || count!=1) throw new ResourceNotFoundException("Pedido no disponible en tu sede.");
    }
    public void requirePaymentOrder(UUID id,UUID organizationId,UUID branchId){
        var auth=SecurityContextHolder.getContext().getAuthentication();
        var actor=tenants.resolveActor(auth);
        var roles=actor.getRoles().stream().map(PermissionCatalog::canonicalRole).collect(java.util.stream.Collectors.toSet());
        if(roles.contains("SUPER_ADMIN") || roles.contains("SOPORTE_PLATAFORMA")
                || Collections.disjoint(roles,Set.of("ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION","CAJERO")))
            throw new org.springframework.security.access.AccessDeniedException("Esta cuenta no puede confirmar pagos operativos.");
        var selected=tenants.operationalScopeForActor(actor,organizationId,branchId);
        if(selected.branchId()==null)throw new IllegalArgumentException("Selecciona la sede del pedido antes de confirmar su pago.");
        if(roles.contains("GERENTE_SEDE") && !selected.branchId().equals(actor.getPrimaryBranchId()))
            throw new org.springframework.security.access.AccessDeniedException("El pago está restringido a tu sede asignada.");
        requireOrder(id,selected.organizationId(),selected.branchId());
    }
    public void requireToken(String token){
        requireToken(token,null,null);
    }
    public void requireToken(String token,UUID organizationId,UUID branchId){
        var s=scope(organizationId,branchId);
        var count=jdbc.queryForObject("SELECT count(*) "+SCOPED_FROM+" AND o.pickup_token=?",Long.class,s.organizationId(),s.branchId(),s.branchId(),token.trim());
        if(count==null || count!=1) throw new ResourceNotFoundException("Ticket no disponible en tu sede.");
    }
}
