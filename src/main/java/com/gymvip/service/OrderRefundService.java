package com.gymvip.service;

import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;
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
public class OrderRefundService {
    private final JdbcTemplate jdbc;private final OrderFinanceScope scopes;private final AuditService audit;
    public OrderRefundService(JdbcTemplate jdbc,OrderFinanceScope scopes,AuditService audit){this.jdbc=jdbc;this.scopes=scopes;this.audit=audit;}
    public record Refund(UUID id,String code,String proof,String method,BigDecimal amountPen,String referenceMasked,String reason,String recordedAt,String cashCode) {}
    public record Detail(UUID orderId,String number,UUID receiptId,int revision,String method,String proof,BigDecimal paidPen,BigDecimal refundedPen,
            BigDecimal remainingPen,boolean canRecord,String blockedReason,List<Refund> items,boolean hasMore) {}
    public record Candidate(UUID id,String cashCode,String method,BigDecimal amountPen,String concept,String createdAt) {}
    public record Result(UUID requestId,UUID orderId,UUID receiptId,UUID refundId,BigDecimal amountPen,int revision) {}

    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Detail detail(Authentication auth,UUID organization,UUID branch,UUID orderId){
        var access=scopes.read(auth,organization,branch);var order=load(access,orderId,false);UUID receipt=(UUID)order.get("receipt_id");
        var rows=jdbc.query("""
                SELECT f.*,m.cash_register_id FROM order_payment_refunds f LEFT JOIN cash_movements m ON m.payment_refund_id=f.id
                WHERE f.receipt_id=? ORDER BY f.recorded_at_utc DESC,f.id DESC LIMIT 101
                """,OrderRefundService::mapRefund,receipt);
        String blocked=access.canRefund()?blocked(order):"Tu cuenta puede consultar; el registro requiere un gerente con permiso de devolución.";
        BigDecimal paid=(BigDecimal)order.get("amount_pen"),returned=(BigDecimal)order.get("refunded_pen");
        return new Detail(orderId,(String)order.get("order_number"),receipt,((Number)order.get("revision")).intValue(),(String)order.get("method"),
                (String)order.get("proof"),paid,returned,paid.subtract(returned),blocked==null,blocked,rows.stream().limit(100).toList(),rows.size()>100);
    }
    @Transactional(readOnly=true)
    public List<Candidate> candidates(Authentication auth,UUID organization,UUID branch,UUID orderId,BigDecimal amount){
        var access=scopes.refund(auth,organization,branch);var order=load(access,orderId,false);amount=money(amount);
        if(blocked(order)!=null || amount.compareTo(((BigDecimal)order.get("amount_pen")).subtract((BigDecimal)order.get("refunded_pen")))>0)return List.of();
        return jdbc.query("""
                SELECT m.id,c.id AS cash_id,m.payment_method,m.amount_pen,m.concept,m.created_at_utc
                FROM cash_movements m JOIN cash_registers c ON c.id=m.cash_register_id
                WHERE m.branch_id=? AND c.branch_id=m.branch_id AND c.organization_id=? AND c.status='ABIERTA' AND c.payment_environment='SANDBOX'
                  AND m.source_module='CAJA_MANUAL' AND m.movement_type='EGRESO' AND m.payment_method=? AND m.amount_pen=?
                  AND m.payment_receipt_id IS NULL AND m.payment_refund_id IS NULL AND m.reverses_id IS NULL
                  AND NOT EXISTS(SELECT 1 FROM cash_movements r WHERE r.reverses_id=m.id)
                ORDER BY m.created_at_utc DESC,m.id DESC LIMIT 50
                """,(r,n)->new Candidate(r.getObject(1,UUID.class),cashCode(r.getObject(2,UUID.class)),r.getString(3),r.getBigDecimal(4),r.getString(5),utc(r,"created_at_utc")),
                branch,access.scope().organizationId(),order.get("method"),amount);
    }
    private Map<String,Object> load(OrderFinanceScope.Access access,UUID orderId,boolean lock){
        var row=jdbc.queryForList("""
                SELECT r.*,r.id AS receipt_id,o.id AS order_id,o.order_number,o.payment_status,o.financial_review_required,
                  EXISTS(SELECT 1 FROM order_payment_refunds f WHERE f.receipt_id=r.id AND f.proof='MANUAL_CONFIRMED') AS prior_manual,
                  EXISTS(SELECT 1 FROM order_payment_receipt_reviews v WHERE v.receipt_id=r.id AND v.reason<>'manual_refund') AS other_review
                FROM supplement_orders o JOIN branches b ON b.id=o.branch_id JOIN order_payment_receipts r ON r.order_id=o.id
                WHERE o.id=? AND b.organization_id=? AND b.id=?
                """+(lock?" FOR UPDATE OF o,r":""),orderId,access.scope().organizationId(),access.scope().branchId()).stream().findFirst()
                .orElseThrow(()->new ResourceNotFoundException("Este pedido no tiene un registro de pago disponible en el ámbito seleccionado."));
        // Related observations must use a fresh statement snapshot after any wait on these rows.
        return lock?load(access,orderId,false):row;
    }
    private static String blocked(Map<String,Object> row){
        if(!"SANDBOX".equals(row.get("environment")))return "El registro no pertenece al piloto de prueba.";
        if("PROVIDER_VERIFIED".equals(row.get("proof")))return "La devolución de pasarela se confirma mediante el circuito del proveedor; no se declara manualmente.";
        if(((BigDecimal)row.get("refunded_pen")).compareTo((BigDecimal)row.get("amount_pen"))>=0)return "El pago ya fue devuelto por completo.";
        if(!"VERIFICADO".equals(row.get("payment_status")))return "El pedido no tiene un pago confirmado disponible para devolver.";
        if(Boolean.TRUE.equals(row.get("other_review")) || ("REVIEW".equals(row.get("status")) || Boolean.TRUE.equals(row.get("financial_review_required"))) && !Boolean.TRUE.equals(row.get("prior_manual")))
            return "Resuelve la revisión financiera independiente antes de registrar una devolución.";
        return null;
    }
    public Result record(Authentication auth,UUID organization,UUID branch,UUID orderId,UUID request,int revision,BigDecimal amount,
            String reason,String reference,UUID existingMovement,boolean disbursementConfirmed){
        var access=scopes.refund(auth,organization,branch);amount=money(amount);reason=text(reason,8,500);reference=text(reference,0,100);
        if(request==null || revision<0 || revision>2147483646 || !disbursementConfirmed)throw new IllegalArgumentException("Confirma la devolución entregada y el intento original.");
        var initial=load(access,orderId,false);UUID receipt=(UUID)initial.get("receipt_id");
        String hash=fingerprint(access.scope().organizationId(),branch,orderId,receipt,revision,amount.toPlainString(),reason,reference,
                existingMovement==null?"NEW":existingMovement.toString(),disbursementConfirmed);
        jdbc.update("INSERT INTO order_payment_refund_commands(actor_account_id,request_id,payload_hash,receipt_id) VALUES (?,?,?,?) ON CONFLICT DO NOTHING",access.actor().getId(),request,hash,receipt);
        var command=jdbc.queryForList("SELECT * FROM order_payment_refund_commands WHERE actor_account_id=? AND request_id=? FOR UPDATE",access.actor().getId(),request).getFirst();
        if(!hash.equals(command.get("payload_hash")) || !receipt.equals(command.get("receipt_id")))throw new ConflictException("Recupera el contenido original de la devolución; no se creó otra.");
        if(command.get("refund_id")!=null)return new Result(request,orderId,receipt,(UUID)command.get("refund_id"),amount,((Number)command.get("result_revision")).intValue());
        var order=load(access,orderId,true);String blocked=blocked(order);if(blocked!=null)throw new ConflictException(blocked);
        if(((Number)order.get("revision")).intValue()!=revision || amount.add((BigDecimal)order.get("refunded_pen")).compareTo((BigDecimal)order.get("amount_pen"))>0)
            throw new ConflictException("El pago o su saldo cambió. Actualiza antes de confirmar.");
        String method=(String)order.get("method");
        if(!"EFECTIVO".equals(method) && reference.isBlank())throw new IllegalArgumentException("Indica la referencia de la devolución efectuada, no la del cobro original.");
        if(!"EFECTIVO".equals(method) && OrderPaymentLedger.hash(reference.toUpperCase(Locale.ROOT)).equals(order.get("identity_hash")))
            throw new IllegalArgumentException("La referencia de devolución debe corresponder a la nueva operación, no al cobro original.");
        String identity=OrderPaymentLedger.hash("EFECTIVO".equals(method) && reference.isBlank()?"COUNTER_REFUND:"+request:"MANUAL_REFUND:"+method+":"+reference.toUpperCase(Locale.ROOT));
        if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM order_payment_refunds WHERE organization_id=? AND method=? AND identity_hash=?)",Boolean.class,access.scope().organizationId(),method,identity)))
            throw new ConflictException("Esta devolución ya tiene un registro. No se descontó otra vez.");
        UUID refund=UUID.randomUUID();
        jdbc.update("""
                INSERT INTO order_payment_refunds(id,receipt_id,organization_id,branch_id,proof,method,identity_hash,reference_masked,amount_pen,reason,recorded_by)
                VALUES (?,?,?,?,'MANUAL_CONFIRMED',?,?,?,?,?,?)
                """,refund,receipt,access.scope().organizationId(),branch,method,identity,mask(reference),amount,reason,auth.getName());
        if(existingMovement!=null)linkExisting(access,order,refund,existingMovement,amount,reference);
        else if("EFECTIVO".equals(method))postCash(access,order,refund,amount,reference,auth.getName());
        else assertNoManualDebit(branch,order,method,reference);
        jdbc.update("INSERT INTO order_payment_receipt_reviews(id,receipt_id,observation_hash,reason,refunded_pen) VALUES (?,?,?,'manual_refund',?)",
                UUID.randomUUID(),receipt,OrderPaymentLedger.hash("REFUND:"+refund),amount.add((BigDecimal)order.get("refunded_pen")));
        jdbc.update("UPDATE supplement_orders SET financial_review_required=true,payment_status=CASE WHEN ? THEN 'DEVUELTO' ELSE payment_status END,updated_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC') WHERE id=?",
                amount.add((BigDecimal)order.get("refunded_pen")).compareTo((BigDecimal)order.get("amount_pen"))==0,orderId);
        jdbc.update("INSERT INTO supplement_order_audit(id,order_id,action,actor,details,created_at_utc) VALUES (?,?, 'MANUAL_REFUND_RECORDED',?,?,(CURRENT_TIMESTAMP AT TIME ZONE 'UTC'))",
                UUID.randomUUID(),orderId,auth.getName(),"Devolución de prueba declarada; sin reposición automática de stock.");
        audit.recordEvent(auth.getName(),"RECORD_ORDER_REFUND","OrderPaymentRefund",refund.toString(),"Devolución manual SANDBOX; motivo="+reason);
        int current=jdbc.queryForObject("SELECT revision FROM order_payment_receipts WHERE id=?",Integer.class,receipt);
        jdbc.update("UPDATE order_payment_refund_commands SET refund_id=?,result_revision=? WHERE actor_account_id=? AND request_id=?",refund,current,access.actor().getId(),request);
        OrderRefundLedger.notifyRefund(jdbc,orderId,refund);
        return new Result(request,orderId,receipt,refund,amount,current);
    }
    private void postCash(OrderFinanceScope.Access access,Map<String,Object> order,UUID refund,BigDecimal amount,String reference,String actor){
        UUID cash=new CashLedgerPosting(jdbc).lockOpenSandbox(access.scope().branchId());
        var box=jdbc.queryForList("SELECT * FROM cash_registers WHERE id=? FOR UPDATE",cash).getFirst();
        if(!access.scope().organizationId().equals(box.get("organization_id")))throw new ConflictException("El turno no coincide con la empresa del pedido.");
        assertNoManualDebit(access.scope().branchId(),order,"EFECTIVO",reference);
        BigDecimal next=((BigDecimal)box.get("expected_closing_pen")).subtract(amount);
        if(next.signum()<0)throw new ConflictException("No hay efectivo esperado suficiente en este turno para registrar la devolución.");
        jdbc.update("""
                INSERT INTO cash_movements(id,cash_register_id,branch_id,movement_type,source_module,amount_pen,payment_method,concept,reference_id,actor_email,payment_refund_id)
                VALUES (?,?,?,'EGRESO','ORDER_REFUND_SANDBOX',?,'EFECTIVO','Devolución de pedido de prueba',?,?,?)
                """,UUID.randomUUID(),cash,access.scope().branchId(),amount,order.get("order_id").toString(),actor,refund);
        jdbc.update("UPDATE cash_registers SET expected_closing_pen=?,revision=revision+1 WHERE id=?",next,cash);
    }
    private void linkExisting(OrderFinanceScope.Access access,Map<String,Object> order,UUID refund,UUID movement,BigDecimal amount,String reference){
        var targets=jdbc.queryForList("SELECT cash_register_id FROM cash_movements WHERE id=? AND branch_id=?",movement,access.scope().branchId());
        if(targets.isEmpty())throw new ConflictException("El egreso no está disponible en esta sede.");
        UUID cash=(UUID)targets.getFirst().get("cash_register_id");
        var boxes=jdbc.queryForList("SELECT * FROM cash_registers WHERE id=? AND branch_id=? AND organization_id=? FOR UPDATE",cash,access.scope().branchId(),access.scope().organizationId());
        if(boxes.isEmpty() || !"ABIERTA".equals(boxes.getFirst().get("status")) || !"SANDBOX".equals(boxes.getFirst().get("payment_environment")))throw new ConflictException("El egreso debe estar en un turno de prueba abierto de esta sede.");
        var row=jdbc.queryForList("SELECT * FROM cash_movements WHERE id=? FOR UPDATE",movement).getFirst();
        String raw=row.get("reference_id")==null?"":row.get("reference_id").toString().trim();
        boolean referenceMatches=raw.isBlank() || raw.equalsIgnoreCase(reference) || raw.equalsIgnoreCase(order.get("order_number").toString()) || raw.equalsIgnoreCase(order.get("order_id").toString());
        if(!cash.equals(row.get("cash_register_id")) || !access.scope().branchId().equals(row.get("branch_id"))
                || !"CAJA_MANUAL".equals(row.get("source_module")) || !"EGRESO".equals(row.get("movement_type")) || !order.get("method").equals(row.get("payment_method"))
                || amount.compareTo((BigDecimal)row.get("amount_pen"))!=0 || row.get("payment_refund_id")!=null || row.get("payment_receipt_id")!=null || row.get("reverses_id")!=null || !referenceMatches
                || Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM cash_movements WHERE reverses_id=?)",Boolean.class,movement)))throw new ConflictException("El egreso cambió o no corresponde a esta devolución. No se descontó dinero.");
        jdbc.update("UPDATE cash_movements SET payment_refund_id=? WHERE id=?",refund,movement);
        jdbc.update("UPDATE cash_registers SET revision=revision+1 WHERE id=?",cash);
    }
    private void assertNoManualDebit(UUID branch,Map<String,Object> order,String method,String reference){
        if(Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM cash_movements m WHERE branch_id=? AND source_module='CAJA_MANUAL' AND movement_type='EGRESO'
                  AND payment_method=? AND payment_refund_id IS NULL AND reverses_id IS NULL
                  AND (upper(trim(reference_id))=upper(?) OR upper(trim(reference_id))=upper(?) OR (?<>'' AND upper(trim(reference_id))=upper(?)))
                  AND NOT EXISTS(SELECT 1 FROM cash_movements r WHERE r.reverses_id=m.id))
                """,Boolean.class,branch,method,order.get("order_number"),order.get("order_id").toString(),reference,reference)))
            throw new ConflictException("Ya existe un egreso manual referenciado. Selecciónalo para no descontar el dinero otra vez.");
    }
    private static BigDecimal money(BigDecimal value){if(value==null || value.signum()<=0 || value.scale()>2 || value.compareTo(new BigDecimal("9999999999.99"))>0)throw new IllegalArgumentException("Indica un importe positivo con hasta dos decimales.");return value.setScale(2);}
    private static String text(String value,int min,int max){String result=value==null?"":value.trim();if(result.length()<min || result.length()>max || result.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Revisa motivo y referencia de la devolución.");return result;}
    private static String fingerprint(Object... fields){StringBuilder value=new StringBuilder();for(Object field:fields){String text=String.valueOf(field);value.append(text.length()).append(':').append(text);}return OrderPaymentLedger.hash(value.toString());}
    private static Refund mapRefund(ResultSet r,int n)throws SQLException {return new Refund(r.getObject("id",UUID.class),"DEV-"+r.getObject("id",UUID.class).toString().substring(0,8).toUpperCase(Locale.ROOT),r.getString("proof"),r.getString("method"),r.getBigDecimal("amount_pen"),r.getString("reference_masked"),r.getString("reason"),utc(r,"recorded_at_utc"),cashCode(r.getObject("cash_register_id",UUID.class)));}
    private static String cashCode(UUID id){return id==null?null:"CAJ-"+id.toString().substring(0,8).toUpperCase(Locale.ROOT);}
    private static String mask(String reference){return reference.isBlank()?"Mostrador":"••••"+reference.substring(Math.max(0,reference.length()-4));}
    private static String utc(ResultSet r,String column)throws SQLException {return r.getTimestamp(column).toLocalDateTime().atOffset(ZoneOffset.UTC).toString();}
}
