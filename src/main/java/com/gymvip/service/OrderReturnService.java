package com.gymvip.service;

import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.ZoneOffset;
import java.util.*;

@Service
@Transactional
public class OrderReturnService {
    private static final Set<String> MODES=Set.of("CANCEL_UNDELIVERED","CONTINUE_ADJUSTMENT","RECEIVE_RETURN","NO_PHYSICAL_RETURN");
    private static final Set<String> DISPOSITIONS=Set.of("RESTOCK","QUARANTINE","DISCARD");
    private final JdbcTemplate jdbc;private final OrderFinanceScope scopes;private final AuditService audit;
    public OrderReturnService(JdbcTemplate jdbc,OrderFinanceScope scopes,AuditService audit){this.jdbc=jdbc;this.scopes=scopes;this.audit=audit;}
    public record Line(UUID itemId,String disposition,int quantity) {}
    public record Item(UUID id,String name,String presentation,int ordered,long handled,long remaining,long restocked,long quarantined,long discarded) {}
    public record History(UUID id,String code,String mode,String reason,String referenceMasked,BigDecimal refundedPen,boolean holdReleased,String recordedAt,
            long restocked,long quarantined,long discarded) {}
    public record Detail(UUID orderId,String number,UUID receiptId,int revision,BigDecimal refundedPen,String orderStatus,String fulfillmentStatus,
            boolean delivered,boolean stockReleased,boolean financialHold,boolean currentClosure,BigDecimal physicalValuePen,BigDecimal uncoveredValuePen,
            List<String> allowedModes,String blockedReason,List<Item> items,List<History> history,boolean hasMore) {}
    public record Result(UUID requestId,UUID orderId,UUID receiptId,UUID settlementId,int revision) {}

    private Map<String,Object> load(OrderFinanceScope.Access access,UUID order,boolean lock){
        var row=jdbc.queryForList("""
                SELECT r.*,r.id AS receipt_id,o.order_number,o.order_status,o.fulfillment_status,o.payment_status,
                    o.stock_reserved,o.stock_released,o.financial_review_required,o.pickup_token_consumed_at_utc,
                    COALESCE((SELECT SUM(f.amount_pen) FROM order_payment_refunds f WHERE f.receipt_id=r.id),0) AS dated_refund,
                    EXISTS(SELECT 1 FROM order_payment_receipt_reviews v WHERE v.receipt_id=r.id AND v.reason<>'manual_refund') AS other_review,
                    (EXISTS(SELECT 1 FROM supplement_gateway_commands c WHERE c.order_id=o.id AND c.status IN ('REQUESTED','UNKNOWN','REVIEW'))
                     OR EXISTS(SELECT 1 FROM supplement_payment_links l WHERE l.order_id=o.id AND l.status NOT IN ('EXPIRED'))) AS gateway_review
                FROM supplement_orders o JOIN branches b ON b.id=o.branch_id JOIN order_payment_receipts r ON r.order_id=o.id
                WHERE o.id=? AND b.organization_id=? AND b.id=?
                """+(lock?" FOR UPDATE OF o,r":""),order,access.scope().organizationId(),access.scope().branchId()).stream().findFirst()
                .orElseThrow(()->new ResourceNotFoundException("No hay un pago conciliado disponible para cerrar esta devolución."));
        return lock?load(access,order,false):row;
    }
    private List<Item> items(UUID order){return jdbc.query("""
            SELECT i.id,i.product_name,i.product_presentation,i.quantity,COALESCE(SUM(l.quantity),0) AS handled,
                COALESCE(SUM(CASE WHEN l.disposition='RESTOCK' THEN l.quantity ELSE 0 END+COALESCE(q.released,0)),0) AS restocked,
                COALESCE(SUM(CASE WHEN l.disposition='QUARANTINE' THEN l.quantity-COALESCE(q.released,0)-COALESCE(q.discarded,0) ELSE 0 END),0) AS quarantined,
                COALESCE(SUM(CASE WHEN l.disposition='DISCARD' THEN l.quantity ELSE 0 END+COALESCE(q.discarded,0)),0) AS discarded
            FROM supplement_order_items i LEFT JOIN order_return_lines l ON l.order_item_id=i.id
            LEFT JOIN(SELECT source_line_id,SUM(quantity) FILTER(WHERE action='RELEASE') AS released,
                SUM(quantity) FILTER(WHERE action='DISCARD') AS discarded FROM inventory_quarantine_reviews GROUP BY source_line_id) q ON q.source_line_id=l.id
            WHERE i.order_id=?
            GROUP BY i.id,i.product_name,i.product_presentation,i.quantity ORDER BY i.id
            """,(r,n)->new Item(r.getObject(1,UUID.class),r.getString(2),r.getString(3),r.getInt(4),r.getLong(5),r.getLong(4)-r.getLong(5),r.getLong(6),r.getLong(7),r.getLong(8)),order);}
    private Map<String,Object> latest(UUID receipt){return jdbc.queryForList("SELECT * FROM order_return_settlements WHERE receipt_id=? ORDER BY receipt_revision_after DESC LIMIT 1",receipt).stream().findFirst().orElse(null);}
    private static boolean delivered(Map<String,Object> row){return "ENTREGADO".equals(row.get("order_status")) || "ENTREGADO".equals(row.get("fulfillment_status")) || row.get("pickup_token_consumed_at_utc")!=null;}
    private static boolean clearable(Map<String,Object> row){return Set.of("COUNTER_CONFIRMED","STAFF_REVIEWED").contains(row.get("proof")) && !Boolean.TRUE.equals(row.get("other_review")) && !Boolean.TRUE.equals(row.get("gateway_review"));}
    private static boolean closed(Map<String,Object> row,Map<String,Object> last){return last!=null && ((BigDecimal)last.get("refunded_snapshot_pen")).compareTo((BigDecimal)row.get("refunded_pen"))==0;}
    private static String blocked(Map<String,Object> row){
        if(!"SANDBOX".equals(row.get("environment")))return "Solo se cierra inventario de devoluciones del piloto de prueba.";
        if(!Set.of("VERIFICADO","DEVUELTO").contains(row.get("payment_status")))return "El estado histórico del pago requiere conciliación antes de cerrar inventario.";
        if(delivered(row) && Boolean.TRUE.equals(row.get("stock_released")))return "La entrega histórica figura con stock liberado. Requiere conciliación antes de volver a recibir o reponer unidades.";
        if(((BigDecimal)row.get("refunded_pen")).signum()<=0)return "Primero debe existir una devolución financiera confirmada.";
        if(((BigDecimal)row.get("refunded_pen")).compareTo((BigDecimal)row.get("dated_refund"))!=0)return "La devolución histórica no tiene desglose verificable; no se reconstruye inventario automáticamente.";
        return null;
    }
    private List<String> modes(Map<String,Object> row,Map<String,Object> last,List<Item> items){
        if(blocked(row)!=null)return List.of();
        if(delivered(row)){
            List<String> allowed=new ArrayList<>();
            if(items.stream().anyMatch(item->item.remaining()>0))allowed.add("RECEIVE_RETURN");
            if(!closed(row,last))allowed.add("NO_PHYSICAL_RETURN");
            return List.copyOf(allowed);
        }
        if(closed(row,last))return List.of();
        boolean full=((BigDecimal)row.get("refunded_pen")).compareTo((BigDecimal)row.get("amount_pen"))==0;
        if(full)return List.of("CANCEL_UNDELIVERED");
        if(clearable(row) && !Boolean.TRUE.equals(row.get("stock_released")) && "VERIFICADO".equals(row.get("payment_status"))
                && Set.of("CONFIRMADO_PREPARACION","LISTO_PARA_RETIRO").contains(row.get("order_status")))return List.of("CONTINUE_ADJUSTMENT");
        return List.of();
    }
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Detail detail(Authentication auth,UUID organization,UUID branch,UUID order){
        var access=scopes.read(auth,organization,branch);var row=load(access,order,false);UUID receipt=(UUID)row.get("receipt_id");var items=items(order);var last=latest(receipt);
        boolean manager=access.canRefund() && OrderFinanceScope.has(auth,"inventory.adjust");
        var allowed=manager?modes(row,last,items):List.<String>of();
        String reason=blocked(row);
        if(reason==null && !manager)reason="Consulta autorizada. El cierre requiere gerente con permisos de devolución, pedidos y ajuste de inventario.";
        if(reason==null && allowed.isEmpty())reason=closed(row,last)?"El cierre operativo de esta devolución ya está registrado.":"La entrega o revisión financiera requiere atención antes de decidir el cierre.";
        var history=jdbc.query("""
                SELECT s.*,COALESCE(SUM(l.quantity) FILTER(WHERE l.disposition='RESTOCK'),0) AS restocked,
                    COALESCE(SUM(l.quantity) FILTER(WHERE l.disposition='QUARANTINE'),0) AS quarantined,
                    COALESCE(SUM(l.quantity) FILTER(WHERE l.disposition='DISCARD'),0) AS discarded
                FROM order_return_settlements s LEFT JOIN order_return_lines l ON l.settlement_id=s.id WHERE s.receipt_id=?
                GROUP BY s.id ORDER BY s.receipt_revision_after DESC LIMIT 51
                """,OrderReturnService::history,receipt);
        BigDecimal physicalValue=physicalValue(order,items,List.of());
        return new Detail(order,(String)row.get("order_number"),receipt,((Number)row.get("revision")).intValue(),(BigDecimal)row.get("refunded_pen"),
                (String)row.get("order_status"),(String)row.get("fulfillment_status"),delivered(row),Boolean.TRUE.equals(row.get("stock_released")),Boolean.TRUE.equals(row.get("financial_review_required")),
                closed(row,last),physicalValue,physicalValue.subtract((BigDecimal)row.get("refunded_pen")).max(BigDecimal.ZERO),allowed,reason,items,history.stream().limit(50).toList(),history.size()>50);
    }
    public Result settle(Authentication auth,UUID organization,UUID branch,UUID order,UUID request,int revision,String mode,String reason,String receivingReference,boolean inspected,List<Line> input){
        var access=scopes.refund(auth,organization,branch);
        if(!OrderFinanceScope.has(auth,"inventory.adjust"))throw new AccessDeniedException("No tienes permiso de ajuste de inventario para cerrar esta devolución.");
        reason=text(reason,8,500);receivingReference=text(receivingReference,0,100);
        if(request==null || revision<0 || revision>2147483646 || !MODES.contains(mode==null?"":mode) || !inspected || input==null || input.size()>600)
            throw new IllegalArgumentException("Selecciona una decisión válida y confirma la revisión física.");
        var lines=input.stream().map(line->{if(line==null || line.itemId()==null || !DISPOSITIONS.contains(line.disposition()==null?"":line.disposition()) || line.quantity()<=0)throw new IllegalArgumentException("Revisa unidades y destino de cada producto.");return line;})
                .sorted(Comparator.comparing((Line line)->line.itemId().toString()).thenComparing(Line::disposition)).toList();
        if(lines.stream().map(line->line.itemId()+":"+line.disposition()).distinct().count()!=lines.size())throw new IllegalArgumentException("No repitas un producto y destino en la misma recepción.");
        load(access,order,false);
        String hash=fingerprint(organization,branch,order,revision,mode,reason,receivingReference,inspected,lines);
        jdbc.update("INSERT INTO order_return_commands(actor_account_id,request_id,order_id,payload_hash) VALUES (?,?,?,?) ON CONFLICT DO NOTHING",access.actor().getId(),request,order,hash);
        var command=jdbc.queryForList("SELECT * FROM order_return_commands WHERE actor_account_id=? AND request_id=? FOR UPDATE",access.actor().getId(),request).getFirst();
        if(!order.equals(command.get("order_id")) || !hash.equals(command.get("payload_hash")))throw new ConflictException("Conserva el contenido original del cierre. No se creó otra recepción.");
        if(command.get("settlement_id")!=null){var row=load(access,order,false);return new Result(request,order,(UUID)row.get("receipt_id"),(UUID)command.get("settlement_id"),((Number)command.get("result_revision")).intValue());}
        var row=load(access,order,true);UUID receipt=(UUID)row.get("receipt_id");var items=items(order);var last=latest(receipt);
        if(((Number)row.get("revision")).intValue()!=revision || !modes(row,last,items).contains(mode))throw new ConflictException("El pago, unidades o estado cambió. Actualiza antes del cierre.");
        validateLines(row,mode,items,lines);
        if("RECEIVE_RETURN".equals(mode) && receivingReference.length()<8)throw new IllegalArgumentException("Indica una referencia de acta/recepción de8 a100 caracteres, distinta para cada recepción física.");
        String referenceHash=receivingReference.isBlank()?null:OrderPaymentLedger.hash(receivingReference.toUpperCase(Locale.ROOT));
        if(referenceHash!=null && Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM order_return_settlements WHERE organization_id=? AND receiving_reference_hash=?)",Boolean.class,access.scope().organizationId(),referenceHash)))
            throw new ConflictException("Esa recepción ya tiene un registro. No se repuso stock otra vez.");
        UUID settlement=UUID.randomUUID();String code="RET-"+settlement.toString().substring(0,8).toUpperCase(Locale.ROOT);
        BigDecimal physicalValue=physicalValue(order,items,lines);
        boolean releaseHold=clearable(row) && physicalValue.compareTo((BigDecimal)row.get("refunded_pen"))<=0;
        String orderStatus=(String)row.get("order_status"),fulfillment=(String)row.get("fulfillment_status");
        if("CANCEL_UNDELIVERED".equals(mode)){orderStatus="CANCELADO";fulfillment="ANULADO";}
        if("CONTINUE_ADJUSTMENT".equals(mode)){orderStatus="CONFIRMADO_PREPARACION";fulfillment="EN_PREPARACION";}
        jdbc.update("""
                INSERT INTO order_return_settlements(id,receipt_id,organization_id,branch_id,mode,receipt_revision_before,receipt_revision_after,
                  refunded_snapshot_pen,physical_value_pen,receiving_reference_hash,reference_masked,reason,hold_released,order_status,fulfillment_status,recorded_by)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,settlement,receipt,access.scope().organizationId(),branch,mode,revision,revision+1,row.get("refunded_pen"),physicalValue,referenceHash,
                receivingReference.isBlank()?"Sin recepción":"••••"+receivingReference.substring(Math.max(0,receivingReference.length()-4)),reason,releaseHold,orderStatus,fulfillment,auth.getName());
        writeLines(access,order,settlement,code,lines,auth.getName());
        if("CANCEL_UNDELIVERED".equals(mode) || "CONTINUE_ADJUSTMENT".equals(mode))jdbc.update("""
                UPDATE supplement_orders SET order_status=?,fulfillment_status=?,stock_released=CASE WHEN ? THEN true ELSE stock_released END,
                  financial_review_required=?,pickup_token=NULL,pickup_token_issued_at_utc=NULL,updated_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC') WHERE id=?
                """,orderStatus,fulfillment,"CANCEL_UNDELIVERED".equals(mode),!releaseHold,order);
        else jdbc.update("UPDATE supplement_orders SET financial_review_required=?,updated_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC') WHERE id=?",!releaseHold,order);
        jdbc.update("UPDATE order_payment_receipts SET revision=revision+1 WHERE id=?",receipt);
        jdbc.update("INSERT INTO supplement_order_audit(id,order_id,action,actor,details,created_at_utc) VALUES (?,?, 'REFUND_OPERATION_CLOSED',?,?,(CURRENT_TIMESTAMP AT TIME ZONE 'UTC'))",
                UUID.randomUUID(),order,auth.getName(),"Cierre operativo "+code+"; decisión="+mode+"; retención financiera independiente="+!releaseHold);
        audit.recordEvent(auth.getName(),"CLOSE_RETURN_OPERATIONS","OrderReturnSettlement",settlement.toString(),mode+"; motivo="+reason);
        jdbc.update("UPDATE order_return_commands SET settlement_id=?,result_revision=? WHERE actor_account_id=? AND request_id=?",settlement,revision+1,access.actor().getId(),request);
        jdbc.update("""
                INSERT INTO notification_outbox(id,idempotency_key,channel,recipient,title,payload,status)
                SELECT ?,?,'PUSH',client_id::text,'Actualización de entrega y devolución',?,'PENDING' FROM supplement_orders WHERE id=?
                ON CONFLICT(idempotency_key) DO NOTHING
                """,UUID.randomUUID(),"return_closure_"+settlement,"Se registró la revisión operativa de tu devolución. Consulta el estado de tu pedido.",order);
        return new Result(request,order,receipt,settlement,revision+1);
    }
    private static void validateLines(Map<String,Object> row,String mode,List<Item> items,List<Line> lines){
        boolean physical="RECEIVE_RETURN".equals(mode) || "CANCEL_UNDELIVERED".equals(mode) && !Boolean.TRUE.equals(row.get("stock_released"));
        if(!physical && !lines.isEmpty() || physical && lines.isEmpty())throw new IllegalArgumentException("Las unidades deben corresponder a la decisión seleccionada.");
        if(!physical)return;
        Map<UUID,Long> quantities=new HashMap<>();for(var line:lines)quantities.merge(line.itemId(),(long)line.quantity(),Long::sum);
        if(quantities.keySet().stream().anyMatch(id->items.stream().noneMatch(item->item.id().equals(id))))throw new ConflictException("Un producto no pertenece a este pedido.");
        for(var item:items){long quantity=quantities.getOrDefault(item.id(),0L);if(quantity>item.remaining() || "CANCEL_UNDELIVERED".equals(mode) && quantity!=item.remaining())throw new ConflictException("Clasifica las unidades pendientes sin superar las compradas o reponer unidades ya recibidas.");}
        if("CANCEL_UNDELIVERED".equals(mode) && !Boolean.TRUE.equals(row.get("stock_reserved")))throw new ConflictException("La reserva histórica no permite reconstruir existencias.");
    }
    private void writeLines(OrderFinanceScope.Access access,UUID order,UUID settlement,String code,List<Line> lines,String actor){
        if(lines.isEmpty())return;
        var products=jdbc.queryForList("SELECT id,supplement_id FROM supplement_order_items WHERE order_id=? ORDER BY supplement_id,id",order);
        Map<UUID,UUID> productByItem=new HashMap<>();for(var row:products)productByItem.put((UUID)row.get("id"),(UUID)row.get("supplement_id"));
        if(lines.stream().anyMatch(line->productByItem.get(line.itemId())==null))throw new ConflictException("Un producto histórico no permite reconstruir existencias de forma segura.");
        var ids=lines.stream().map(line->productByItem.get(line.itemId())).distinct().sorted(Comparator.comparing(UUID::toString)).toList();
        for(UUID id:ids){var product=jdbc.queryForList("SELECT branch_id FROM supplements WHERE id=? FOR UPDATE",id);if(product.isEmpty())throw new ConflictException("Un producto ya no está disponible para revisar su inventario.");
            UUID owner=(UUID)product.getFirst().get("branch_id");boolean legacy=owner==null && TenantScopeResolver.DEFAULT_ORG_ID.equals(access.scope().organizationId()) && TenantScopeResolver.DEFAULT_BRANCH_ID.equals(access.scope().branchId());
            if(!legacy && !access.scope().branchId().equals(owner))throw new ConflictException("El inventario de un producto no coincide con la sede original del pedido.");}
        for(var line:lines){UUID movement=null;
            if("RESTOCK".equals(line.disposition())){
                UUID product=productByItem.get(line.itemId());int previous=jdbc.queryForObject("SELECT stock FROM supplements WHERE id=?",Integer.class,product);
                if(previous<0 || line.quantity()>Integer.MAX_VALUE-previous)throw new ConflictException("La reposición supera el rango permitido de inventario.");
                int next=previous+line.quantity();movement=UUID.randomUUID();
                jdbc.update("""
                        UPDATE supplements SET stock=?,version=version+1,availability=CASE WHEN availability IN ('DISPONIBLE','AGOTADO') THEN 'DISPONIBLE' ELSE availability END,
                          updated_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC') WHERE id=?
                        """,next,product);
                jdbc.update("""
                        INSERT INTO supplement_stock_movements(id,supplement_id,movement_type,quantity,previous_stock,new_stock,reason,actor,created_at_utc)
                        VALUES (?,?,'ENTRADA',?,?,?,?,?,(CURRENT_TIMESTAMP AT TIME ZONE 'UTC'))
                        """,movement,product,line.quantity(),previous,next,"DEVOLUCION_"+code,actor);
            }
            jdbc.update("INSERT INTO order_return_lines(id,settlement_id,order_item_id,disposition,quantity,stock_movement_id) VALUES (?,?,?,?,?,?)",
                    UUID.randomUUID(),settlement,line.itemId(),line.disposition(),line.quantity(),movement);
        }
    }
    private BigDecimal physicalValue(UUID order,List<Item> items,List<Line> lines){
        Map<UUID,Long> quantities=new HashMap<>();for(var item:items)quantities.put(item.id(),item.handled());
        for(var line:lines)quantities.merge(line.itemId(),(long)line.quantity(),Long::sum);
        BigDecimal total=BigDecimal.ZERO;
        for(var item:jdbc.queryForList("SELECT id,unit_final_price_pen FROM supplement_order_items WHERE order_id=?",order)){
            long quantity=quantities.getOrDefault((UUID)item.get("id"),0L);if(quantity==0)continue;
            BigDecimal price=(BigDecimal)item.get("unit_final_price_pen");
            if(price==null || price.signum()<0)throw new ConflictException("El precio histórico no permite cerrar el valor de las unidades de forma segura.");
            total=total.add(price.multiply(BigDecimal.valueOf(quantity)));
        }
        if(total.compareTo(new BigDecimal("9999999999.99"))>0)throw new ConflictException("El valor de inventario requiere revisión antes de cerrar.");
        return total;
    }
    private static History history(ResultSet r,int n)throws SQLException {UUID id=r.getObject("id",UUID.class);return new History(id,"RET-"+id.toString().substring(0,8).toUpperCase(Locale.ROOT),r.getString("mode"),r.getString("reason"),r.getString("reference_masked"),r.getBigDecimal("refunded_snapshot_pen"),r.getBoolean("hold_released"),r.getTimestamp("recorded_at_utc").toLocalDateTime().atOffset(ZoneOffset.UTC).toString(),r.getLong("restocked"),r.getLong("quarantined"),r.getLong("discarded"));}
    private static String text(String value,int min,int max){String text=value==null?"":value.trim();if(text.length()<min || text.length()>max || text.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Revisa motivo y referencia de recepción.");return text;}
    private static String fingerprint(Object... values){StringBuilder text=new StringBuilder();for(Object value:values){String part=String.valueOf(value);text.append(part.length()).append(':').append(part);}return OrderPaymentLedger.hash(text.toString());}
}
