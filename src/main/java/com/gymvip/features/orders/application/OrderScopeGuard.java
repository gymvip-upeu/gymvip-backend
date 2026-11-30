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
    private TenantScopeResolver.OperationalScope scope(){return tenants.operationalScope(SecurityContextHolder.getContext().getAuthentication(),null,null);}
    private static final String FROM=" FROM supplement_orders o JOIN branches b ON b.id=o.branch_id WHERE b.organization_id=? AND (CAST(? AS uuid) IS NULL OR o.branch_id=?) ";
    public List<UUID> ids(String status){
        var s=scope(); var filter=status==null || status.isBlank() || status.equalsIgnoreCase("TODOS")?null:status.toUpperCase(Locale.ROOT);
        return jdbc.query("SELECT o.id"+FROM+"AND (CAST(? AS varchar) IS NULL OR o.order_status=?) ORDER BY o.created_at_utc DESC LIMIT 100",(r,n)->r.getObject(1,UUID.class),s.organizationId(),s.branchId(),s.branchId(),filter,filter);
    }
    public void requireOrder(UUID id){
        var s=scope();
        var count=jdbc.queryForObject("SELECT count(*)"+FROM+"AND o.id=?",Long.class,s.organizationId(),s.branchId(),s.branchId(),id);
        if(count==null || count!=1) throw new ResourceNotFoundException("Pedido no disponible en tu sede.");
    }
    public void requireToken(String token){
        var s=scope();
        var count=jdbc.queryForObject("SELECT count(*)"+FROM+"AND o.pickup_token=?",Long.class,s.organizationId(),s.branchId(),s.branchId(),token.trim());
        if(count==null || count!=1) throw new ResourceNotFoundException("Ticket no disponible en tu sede.");
    }
}
