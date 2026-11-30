package com.gymvip.features.orders.application;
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
    static final String SCOPED_FROM="""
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
    public void requireToken(String token){
        requireToken(token,null,null);
    }
    public void requireToken(String token,UUID organizationId,UUID branchId){
        var s=scope(organizationId,branchId);
        var count=jdbc.queryForObject("SELECT count(*) "+SCOPED_FROM+" AND o.pickup_token=?",Long.class,s.organizationId(),s.branchId(),s.branchId(),token.trim());
        if(count==null || count!=1) throw new ResourceNotFoundException("Ticket no disponible en tu sede.");
    }
}
