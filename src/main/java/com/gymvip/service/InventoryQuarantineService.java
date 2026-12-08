package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.security.PermissionCatalog;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.ZoneOffset;
import java.util.*;
import java.util.stream.Collectors;

@Service
@Transactional
public class InventoryQuarantineService {
    private static final Set<String> READ=Set.of("SUPER_ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","INVENTARIO","COMPRAS","RECEPCION","CAJERO","AUDITOR_EMPRESA","CONTADOR");
    private static final Set<String> WRITE=Set.of("ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","INVENTARIO");
    private static final Set<String> ACTIONS=Set.of("RELEASE","DISCARD","RETAIN");
    private final JdbcTemplate jdbc;private final TenantScopeResolver tenants;private final AuditService audit;private final boolean enabled;
    public InventoryQuarantineService(JdbcTemplate jdbc,TenantScopeResolver tenants,AuditService audit,@Value("${GYMVIP_POS_SANDBOX_ENABLED:false}") boolean enabled){this.jdbc=jdbc;this.tenants=tenants;this.audit=audit;this.enabled=enabled;}
    public record Batch(UUID id,String code,String returnCode,String orderNumber,String product,String presentation,int original,long released,long discarded,long remaining,int revision,String receivedAt,boolean canReview) {}
    public record Page(List<Batch> items,int page,int size,boolean hasNext) {}
    public record Review(UUID id,String code,String action,int quantity,String referenceMasked,String reason,boolean eligibleForSale,String recordedAt) {}
    public record Detail(Batch batch,List<Review> history,boolean hasMore) {}
    public record Result(UUID requestId,UUID batchId,UUID reviewId,int revision) {}
    private record Access(Account actor,TenantScopeResolver.OperationalScope scope,boolean canReview) {}
    private static final String SELECT="""
            SELECT l.id AS batch_id,l.quantity AS original,s.id AS return_id,o.order_number,i.supplement_id,i.product_name,i.product_presentation,
                s.recorded_at_utc AS received_at,COALESCE(st.revision,0) AS revision,
                COALESCE(q.released,0) AS released,COALESCE(q.discarded,0) AS discarded,
                l.quantity-COALESCE(q.released,0)-COALESCE(q.discarded,0) AS remaining
            FROM order_return_lines l JOIN order_return_settlements s ON s.id=l.settlement_id
            JOIN order_payment_receipts r ON r.id=s.receipt_id AND r.environment='SANDBOX'
            JOIN supplement_order_items i ON i.id=l.order_item_id JOIN supplement_orders o ON o.id=i.order_id AND o.id=r.order_id
            LEFT JOIN inventory_quarantine_state st ON st.source_line_id=l.id
            LEFT JOIN LATERAL(SELECT SUM(qr.quantity) FILTER(WHERE qr.action='RELEASE') AS released,
                SUM(qr.quantity) FILTER(WHERE qr.action='DISCARD') AS discarded FROM inventory_quarantine_reviews qr WHERE qr.source_line_id=l.id) q ON true
            WHERE l.disposition='QUARANTINE' AND s.organization_id=? AND s.branch_id=?
            """;
    private Access access(Authentication auth,UUID organization,UUID branch,boolean write){
        Account actor=tenants.resolveActor(auth);var roles=actor.getRoles().stream().map(PermissionCatalog::canonicalRole).collect(Collectors.toSet());
        if(Collections.disjoint(roles,READ) || roles.contains("SOPORTE_PLATAFORMA") || !has(auth,"inventory.read"))throw new AccessDeniedException("No tienes acceso al inventario en cuarentena.");
        if(branch==null || roles.contains("SUPER_ADMIN") && organization==null)throw new IllegalArgumentException("Selecciona empresa y sede para revisar cuarentena.");
        var scope=tenants.operationalScopeForActor(actor,organization,branch);
        if(!branch.equals(scope.branchId()) || organization!=null && !organization.equals(scope.organizationId()))throw new AccessDeniedException("El lote no coincide con tu ámbito autorizado.");
        boolean can=enabled && !roles.contains("SUPER_ADMIN") && !Collections.disjoint(roles,WRITE) && has(auth,"inventory.adjust")
                && (!(roles.contains("GERENTE_SEDE") || roles.contains("INVENTARIO")) || branch.equals(actor.getPrimaryBranchId()));
        if(write && !can)throw new AccessDeniedException("La revisión requiere gerente o encargado de inventario con permiso de ajuste y sede autorizada.");
        return new Access(actor,scope,can);
    }
    private static boolean has(Authentication auth,String permission){return auth.getAuthorities().stream().anyMatch(a->a.getAuthority().equals(permission));}
    @Transactional(readOnly=true)
    public Page list(Authentication auth,UUID organization,UUID branch,String state,String query,int page,int size){
        var access=access(auth,organization,branch,false);state=state==null?"OPEN":state;query=text(query,0,80).toUpperCase(Locale.ROOT);
        if(!Set.of("OPEN","RESOLVED","ALL").contains(state) || page<0 || page>5000 || size<1 || size>50)throw new IllegalArgumentException("Selecciona estado y página válidos para consultar cuarentena.");
        String like="%"+query.replace("!","!!").replace("%","!%").replace("_","!_")+"%";
        var rows=jdbc.query("SELECT * FROM ("+SELECT+") lots WHERE (?='ALL' OR (?='OPEN' AND remaining>0) OR (?='RESOLVED' AND remaining=0)) "
                +"AND (?='' OR upper(product_name) LIKE ? ESCAPE '!' OR upper(order_number) LIKE ? ESCAPE '!' OR ('CUA-'||upper(substr(batch_id::text,1,8))) LIKE ? ESCAPE '!') "
                +"ORDER BY received_at DESC,batch_id DESC LIMIT ? OFFSET ?",(r,n)->batch(r,access.canReview()),access.scope().organizationId(),branch,state,state,state,query,like,like,like,size+1,page*size);
        return new Page(rows.stream().limit(size).toList(),page,size,rows.size()>size);
    }
    private Batch load(Access access,UUID id,boolean lock){
        if(lock){
            var ids=jdbc.query(SELECT+" AND l.id=? FOR UPDATE OF l",(r,n)->r.getObject("batch_id",UUID.class),access.scope().organizationId(),access.scope().branchId(),id);
            if(ids.isEmpty())throw new ResourceNotFoundException("Lote no disponible en esta empresa y sede.");
        }
        return jdbc.query(SELECT+" AND l.id=?",(r,n)->batch(r,access.canReview()),access.scope().organizationId(),access.scope().branchId(),id).stream().findFirst()
                .orElseThrow(()->new ResourceNotFoundException("Lote no disponible en esta empresa y sede."));
    }
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Detail detail(Authentication auth,UUID organization,UUID branch,UUID id){
        var access=access(auth,organization,branch,false);Batch batch=load(access,id,false);
        var history=jdbc.query("SELECT * FROM inventory_quarantine_reviews WHERE source_line_id=? ORDER BY revision_after DESC LIMIT 101",(r,n)->new Review(r.getObject("id",UUID.class),code("REV",r.getObject("id",UUID.class)),
                r.getString("action"),r.getInt("quantity"),r.getString("reference_masked"),r.getString("reason"),r.getBoolean("eligible_for_sale"),utc(r,"recorded_at_utc")),id);
        return new Detail(batch,history.stream().limit(100).toList(),history.size()>100);
    }
    public Result review(Authentication auth,UUID organization,UUID branch,UUID id,UUID request,int revision,String action,int quantity,String reason,String reference,boolean inspected,boolean eligibleForSale){
        var access=access(auth,organization,branch,true);reason=text(reason,8,500);reference=text(reference,8,100);
        if(request==null || revision<0 || revision>2147483646 || !ACTIONS.contains(action==null?"":action) || quantity<=0 || !inspected || eligibleForSale!="RELEASE".equals(action))
            throw new IllegalArgumentException("Revisa acción, unidades enteras e inspección; liberar requiere aptitud para venta explícita.");
        load(access,id,false);String hash=fingerprint(access.scope().organizationId(),branch,id,revision,action,quantity,reason,reference,inspected,eligibleForSale);
        jdbc.update("INSERT INTO inventory_quarantine_commands(actor_account_id,request_id,source_line_id,payload_hash) VALUES (?,?,?,?) ON CONFLICT DO NOTHING",access.actor().getId(),request,id,hash);
        var command=jdbc.queryForList("SELECT * FROM inventory_quarantine_commands WHERE actor_account_id=? AND request_id=? FOR UPDATE",access.actor().getId(),request).getFirst();
        if(!id.equals(command.get("source_line_id")) || !hash.equals(command.get("payload_hash")))throw new ConflictException("Conserva el lote y contenido originales del intento de inspección.");
        if(command.get("review_id")!=null)return new Result(request,id,(UUID)command.get("review_id"),((Number)command.get("result_revision")).intValue());
        Batch batch=load(access,id,true);
        if(batch.revision()!=revision || !batch.canReview() || quantity>batch.remaining())throw new ConflictException("El lote o su saldo cambió. Actualiza antes de volver a clasificar.");
        jdbc.update("INSERT INTO inventory_quarantine_state(source_line_id) VALUES (?) ON CONFLICT DO NOTHING",id);
        String referenceHash=OrderPaymentLedger.hash(reference.toUpperCase(Locale.ROOT));
        if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM inventory_quarantine_reviews WHERE source_line_id=? AND reference_hash=? AND action=?)",Boolean.class,id,referenceHash,action)))
            throw new ConflictException("Esa inspección y decisión ya están registradas para el lote. No se movió stock otra vez.");
        UUID movement=null,review=UUID.randomUUID();
        if("RELEASE".equals(action))movement=release(access,id,quantity,auth.getName());
        jdbc.update("""
                INSERT INTO inventory_quarantine_reviews(id,source_line_id,organization_id,branch_id,action,quantity,revision_before,revision_after,
                    reference_hash,reference_masked,reason,inspected,eligible_for_sale,stock_movement_id,actor_account_id)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,review,id,access.scope().organizationId(),branch,action,quantity,revision,revision+1,referenceHash,"••••"+reference.substring(reference.length()-4),reason,true,eligibleForSale,movement,access.actor().getId());
        audit.recordEvent(auth.getName(),"REVIEW_INVENTORY_QUARANTINE","InventoryQuarantineReview",review.toString(),action+" de "+quantity+" unidades; motivo="+reason);
        jdbc.update("UPDATE inventory_quarantine_commands SET review_id=?,result_revision=? WHERE actor_account_id=? AND request_id=?",review,revision+1,access.actor().getId(),request);
        return new Result(request,id,review,revision+1);
    }
    private UUID release(Access access,UUID source,int quantity,String actor){
        UUID product=jdbc.queryForObject("SELECT i.supplement_id FROM order_return_lines l JOIN supplement_order_items i ON i.id=l.order_item_id WHERE l.id=?",UUID.class,source);
        if(product==null)throw new ConflictException("El producto histórico no permite liberar inventario de forma segura.");
        var rows=jdbc.queryForList("SELECT branch_id,stock FROM supplements WHERE id=? FOR UPDATE",product);
        if(rows.isEmpty())throw new ConflictException("El producto ya no está disponible para revisar su inventario.");
        var row=rows.getFirst();UUID owner=(UUID)row.get("branch_id");boolean legacy=owner==null && TenantScopeResolver.DEFAULT_ORG_ID.equals(access.scope().organizationId()) && TenantScopeResolver.DEFAULT_BRANCH_ID.equals(access.scope().branchId());
        if(!legacy && !access.scope().branchId().equals(owner))throw new ConflictException("El producto no pertenece al inventario autorizado de la sede original.");
        int previous=((Number)row.get("stock")).intValue();if(previous<0 || quantity>Integer.MAX_VALUE-previous)throw new ConflictException("La liberación supera el rango permitido de existencias.");
        int next=previous+quantity;UUID movement=UUID.randomUUID();
        jdbc.update("UPDATE supplements SET stock=?,version=version+1,availability=CASE WHEN availability IN ('DISPONIBLE','AGOTADO') THEN 'DISPONIBLE' ELSE availability END,updated_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC') WHERE id=?",next,product);
        jdbc.update("""
                INSERT INTO supplement_stock_movements(id,supplement_id,movement_type,quantity,previous_stock,new_stock,reason,actor,created_at_utc)
                VALUES (?,?,'ENTRADA',?,?,?,?,?,(CURRENT_TIMESTAMP AT TIME ZONE 'UTC'))
                """,movement,product,quantity,previous,next,"LIBERACION_CUARENTENA_"+code("CUA",source),actor);
        return movement;
    }
    private static Batch batch(ResultSet r,boolean can)throws SQLException {UUID id=r.getObject("batch_id",UUID.class);long remaining=r.getLong("remaining");return new Batch(id,code("CUA",id),code("RET",r.getObject("return_id",UUID.class)),r.getString("order_number"),r.getString("product_name"),r.getString("product_presentation"),r.getInt("original"),r.getLong("released"),r.getLong("discarded"),remaining,r.getInt("revision"),utc(r,"received_at"),can && remaining>0);}
    private static String utc(ResultSet r,String field)throws SQLException {return r.getTimestamp(field).toLocalDateTime().atOffset(ZoneOffset.UTC).toString();}
    private static String code(String prefix,UUID id){return prefix+"-"+id.toString().substring(0,8).toUpperCase(Locale.ROOT);}
    private static String text(String value,int min,int max){String text=value==null?"":value.trim();if(text.length()<min || text.length()>max || text.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Revisa texto, motivo y referencia de inspección.");return text;}
    private static String fingerprint(Object... values){StringBuilder result=new StringBuilder();for(Object value:values){String text=String.valueOf(value);result.append(text.length()).append(':').append(text);}return OrderPaymentLedger.hash(result.toString());}
}
