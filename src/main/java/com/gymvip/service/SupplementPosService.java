package com.gymvip.service;

import com.gymvip.dto.SupplementOrderDtos.*;
import com.gymvip.dto.SupplementPosRequest;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.repository.MemberSupplementStock;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

@Service
@Transactional
public class SupplementPosService {
    private static final Set<String> ROLES=Set.of("ADMIN","ADMIN_EMPRESA","GERENTE","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION","CAJERO");
    private final JdbcTemplate jdbc;
    private final SupplementOrderService orders;
    private final TenantScopeResolver tenants;
    private final boolean enabled;
    public SupplementPosService(JdbcTemplate jdbc,SupplementOrderService orders,TenantScopeResolver tenants,
            @Value("${GYMVIP_POS_SANDBOX_ENABLED:false}") boolean enabled){
        this.jdbc=jdbc;this.orders=orders;this.tenants=tenants;this.enabled=enabled;
    }
    public OrderDetailDto create(Authentication auth,UUID organizationId,UUID branchId,SupplementPosRequest request){
        if(!enabled)throw new ConflictException("La venta de mostrador de prueba no está habilitada. No se registró un cobro.");
        var actor=tenants.resolveActor(auth);
        var roles=actor.getRoles();
        if(roles==null||Collections.disjoint(roles,ROLES)||roles.contains("SUPER_ADMIN")||roles.contains("SOPORTE_PLATAFORMA")
                ||auth.getAuthorities().stream().noneMatch(a->a.getAuthority().equals("orders.dispatch"))
                ||auth.getAuthorities().stream().noneMatch(a->a.getAuthority().equals("payments.create")))
            throw new AccessDeniedException("No tienes permiso para registrar ventas de mostrador.");
        if(branchId==null)throw new IllegalArgumentException("Selecciona la sede de la venta.");
        if(roles.contains("GERENTE_SEDE")&&!Objects.equals(actor.getPrimaryBranchId(),branchId))
            throw new AccessDeniedException("La venta de mostrador está restringida a tu sede asignada.");
        var scope=tenants.operationalScopeForActor(actor,organizationId,branchId);
        List<Map.Entry<UUID,Integer>> items=validatedItems(request);
        String notes=request.customerNotes()==null?null:request.customerNotes().trim();
        String fingerprint=fingerprint(scope,request,items,notes);
        // Insert and lock share the order transaction. A simultaneous retry waits for its committed result.
        jdbc.update("INSERT INTO supplement_pos_commands(actor_account_id,request_id,payload_hash) VALUES(?,?,?) ON CONFLICT DO NOTHING",
            actor.getId(),request.requestId(),fingerprint);
        var commands=jdbc.query("SELECT payload_hash,order_id FROM supplement_pos_commands WHERE actor_account_id=? AND request_id=? FOR UPDATE",
            (r,n)->new Command(r.getString(1),r.getObject(2,UUID.class)),actor.getId(),request.requestId());
        if(commands.size()!=1)throw new ConflictException("No se pudo reservar la solicitud de venta. Reintenta con la misma solicitud.");
        var command=commands.getFirst();
        if(!fingerprint.equals(command.hash()))throw new ConflictException("Esta solicitud ya corresponde a otra venta. Conserva su contenido para reintentar.");
        // Resolve the current customer even on replay; a transfer or deactivated account cannot expose another scope.
        var customers=jdbc.query("""
            SELECT a.id FROM clients c JOIN accounts a ON a.id=c.account_id
            JOIN branches b ON b.id=COALESCE(c.branch_id,a.primary_branch_id)
            WHERE c.id=? AND b.id=? AND b.organization_id=? AND b.status='ACTIVO'
            AND c.status='ACTIVO' AND a.status='ACTIVO'
            AND COALESCE(a.organization_id,b.organization_id)=b.organization_id
            AND EXISTS(SELECT 1 FROM account_roles ar WHERE ar.account_id=a.id AND ar.role_id='CLIENTE')
            FOR UPDATE OF c
            """,(r,n)->r.getObject(1,UUID.class),request.clientId(),scope.branchId(),scope.organizationId());
        if(customers.size()!=1)throw new ResourceNotFoundException("El socio no tiene una cuenta activa disponible en esta sede.");
        if(command.orderId()!=null)return orders.getOrderById(command.orderId());
        UUID cashRegister=new CashLedgerPosting(jdbc).lockOpenSandbox(scope.branchId());
        var stockScope=new MemberSupplementStock(scope.branchId(),TenantScopeResolver.DEFAULT_ORG_ID.equals(scope.organizationId())
            &&TenantScopeResolver.DEFAULT_BRANCH_ID.equals(scope.branchId()));
        var order=orders.createOrder(customers.getFirst(),request.clientId(),stockScope,items,
            new CheckoutRequest("EFECTIVO_MOSTRADOR",notes,null),auth.getName());
        jdbc.update("UPDATE supplement_orders SET payment_environment='SANDBOX' WHERE id=?",order.id());
        jdbc.update("UPDATE supplement_pos_commands SET order_id=?,cash_register_id=? WHERE actor_account_id=? AND request_id=?",order.id(),cashRegister,actor.getId(),request.requestId());
        jdbc.update("UPDATE cash_registers SET revision=revision+1 WHERE id=?",cashRegister);
        return orders.getOrderById(order.id());
    }
    private record Command(String hash,UUID orderId){}
    private static List<Map.Entry<UUID,Integer>> validatedItems(SupplementPosRequest request){
        if(request==null||request.requestId()==null||request.clientId()==null||request.items()==null||request.items().isEmpty()||request.items().size()>50
                ||request.customerNotes()!=null&&request.customerNotes().length()>500)
            throw new IllegalArgumentException("Revisa el socio, la solicitud y los productos de la venta.");
        Set<UUID> ids=new HashSet<>();
        List<Map.Entry<UUID,Integer>> items=new ArrayList<>();
        for(var item:request.items()){
            if(item==null||item.supplementId()==null||item.quantity()<1||item.quantity()>20||!ids.add(item.supplementId()))
                throw new IllegalArgumentException("Cada producto debe aparecer una vez, con cantidad entre 1 y 20.");
            items.add(Map.entry(item.supplementId(),item.quantity()));
        }
        items.sort(Map.Entry.comparingByKey());
        return items;
    }
    private static String fingerprint(TenantScopeResolver.OperationalScope scope,SupplementPosRequest request,List<Map.Entry<UUID,Integer>> items,String notes){
        StringBuilder payload=new StringBuilder().append(scope.organizationId()).append('\n').append(scope.branchId()).append('\n').append(request.clientId());
        for(var item:items)payload.append('\n').append(item.getKey()).append(':').append(item.getValue());
        payload.append('\n').append(notes==null?"":notes);
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload.toString().getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException impossible){throw new IllegalStateException("No se pudo identificar la solicitud.");}
    }
}
