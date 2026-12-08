package com.gymvip.service;

import com.gymvip.exception.ConflictException;
import org.springframework.jdbc.core.JdbcTemplate;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Called inside the order transaction, with its order row locked. Never charges or calls providers. */
public final class OrderPaymentLedger {
    private final JdbcTemplate jdbc;
    public OrderPaymentLedger(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    private record Receipt(UUID id,boolean created) {}

    public void recordManual(UUID orderId,BigDecimal amount,String actor,UUID existingMovementId) {
        var order=order(orderId);
        if(!"SANDBOX".equals(order.get("payment_environment"))) return;
        exact(amount,(BigDecimal)order.get("total_pen"));
        if(Boolean.TRUE.equals(order.get("financial_review_required"))) throw new ConflictException("El pedido requiere revisión financiera antes de confirmar un pago.");
        String method=method((String)order.get("payment_method"));
        if("TARJETA".equals(method)) throw new ConflictException("La tarjeta requiere verificación del proveedor, no aprobación manual.");
        String provider="EFECTIVO".equals(method)?"COUNTER":"MANUAL_"+method;
        String reference="EFECTIVO".equals(method)?"ORDER:"+orderId:reference(order.get("payment_reference")).toUpperCase(Locale.ROOT);
        if(!"EFECTIVO".equals(method) && (!"EVIDENCIA_SUBIDA".equals(order.get("payment_status")) || !"PAGADO_POR_VERIFICAR".equals(order.get("order_status"))))
            throw new ConflictException("Revisa la evidencia y la referencia del pago antes de aprobarlo.");
        Receipt receipt=record(orderId,order,amount,provider,reference,"EFECTIVO".equals(method)?"COUNTER_CONFIRMED":"STAFF_REVIEWED",method,actor);
        if(!receipt.created()) { validateExistingMovement(receipt.id(),existingMovementId); return; }
        if(existingMovementId!=null) linkManual(receipt.id(),order,existingMovementId,actor);
        else if("EFECTIVO".equals(method)) postCash(receipt.id(),orderId,order,amount,actor);
    }

    public void recordProvider(UUID orderId,BigDecimal amount,String provider,String reference) {
        var order=order(orderId);
        if(!"SANDBOX".equals(order.get("payment_environment"))) return;
        if(!Set.of("MERCADOPAGO_SANDBOX","CULQI").contains(provider) || !"TARJETA_PASARELA".equals(order.get("payment_method")))
            throw new IllegalArgumentException("Proveedor o medio de conciliación no autorizado.");
        exact(amount,(BigDecimal)order.get("total_pen"));
        record(orderId,order,amount,provider,reference(reference),"PROVIDER_VERIFIED","TARJETA",provider);
    }

    public boolean providerReplay(UUID orderId,BigDecimal amount,String provider,String reference) {
        var records=jdbc.queryForList("SELECT * FROM order_payment_receipts WHERE order_id=?",orderId);
        if(records.isEmpty()) return false;
        var receipt=records.getFirst();
        return "RECORDED".equals(receipt.get("status")) && provider.equals(receipt.get("provider"))
                && hash(reference(reference)).equals(receipt.get("identity_hash")) && amount!=null
                && ((BigDecimal)receipt.get("amount_pen")).compareTo(amount)==0;
    }

    public void manualReplay(UUID orderId,BigDecimal amount,UUID existingMovement) {
        var records=jdbc.queryForList("SELECT id,amount_pen,status FROM order_payment_receipts WHERE order_id=?",orderId);
        if(records.isEmpty()) return; // No automatic reconstruction of earlier verified orders.
        if(!"RECORDED".equals(records.getFirst().get("status")))throw new ConflictException("El registro de pago está en revisión.");
        exact(amount,(BigDecimal)records.getFirst().get("amount_pen"));
        validateExistingMovement((UUID)records.getFirst().get("id"),existingMovement);
    }

    private Map<String,Object> order(UUID id) {
        var orders=jdbc.queryForList("""
                SELECT o.*,b.organization_id,p.cash_register_id,
                    CASE WHEN p.order_id IS NULL THEN 'APP' ELSE 'POS' END AS source
                FROM supplement_orders o LEFT JOIN branches b ON b.id=o.branch_id
                LEFT JOIN supplement_pos_commands p ON p.order_id=o.id WHERE o.id=?
                """,id);
        if(orders.size()!=1) throw new ConflictException("El pedido no está disponible para conciliación.");
        return orders.getFirst();
    }

    private Receipt record(UUID orderId,Map<String,Object> order,BigDecimal amount,String provider,String reference,String proof,String method,String actor) {
        if(order.get("organization_id")==null || order.get("branch_id")==null) throw new ConflictException("El pedido no tiene un ámbito válido para registrar el pago.");
        String identity=hash(reference),masked="COUNTER".equals(provider)?"Mostrador":"••••"+reference.substring(Math.max(0,reference.length()-4));
        UUID id=UUID.randomUUID();
        int inserted=jdbc.update("""
                INSERT INTO order_payment_receipts(id,order_id,organization_id,branch_id,environment,source,method,proof,provider,identity_hash,reference_masked,amount_pen,recorded_by)
                VALUES (?,?,?,?,'SANDBOX',?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
                """,id,orderId,order.get("organization_id"),order.get("branch_id"),order.get("source"),method,proof,provider,identity,masked,amount,actor);
        if(inserted==1)return new Receipt(id,true);
        var existing=jdbc.queryForList("SELECT * FROM order_payment_receipts WHERE order_id=?",orderId);
        if(existing.size()!=1)throw new ConflictException("Esta referencia de pago ya tiene un registro. No se duplicó el ingreso.");
        var row=existing.getFirst();
        if(!provider.equals(row.get("provider")) || !identity.equals(row.get("identity_hash")) || !proof.equals(row.get("proof"))
                || !method.equals(row.get("method")) || !order.get("source").equals(row.get("source"))
                || ((BigDecimal)row.get("amount_pen")).compareTo(amount)!=0 || !"RECORDED".equals(row.get("status")))
            throw new ConflictException("El pedido ya tiene otro registro o está en revisión. No se reemplazó su pago.");
        return new Receipt((UUID)row.get("id"),false);
    }

    private void postCash(UUID receipt,UUID orderId,Map<String,Object> order,BigDecimal amount,String actor) {
        UUID register="POS".equals(order.get("source"))?(UUID)order.get("cash_register_id"):new CashLedgerPosting(jdbc).lockOpenSandbox((UUID)order.get("branch_id"));
        if(register==null)throw new ConflictException("Asigna el pedido POS a un turno de prueba antes de confirmar efectivo.");
        var boxes=jdbc.queryForList("SELECT * FROM cash_registers WHERE id=? FOR UPDATE",register);
        if(boxes.size()!=1 || !"ABIERTA".equals(boxes.getFirst().get("status")) || !"SANDBOX".equals(boxes.getFirst().get("payment_environment"))
                || !order.get("branch_id").equals(boxes.getFirst().get("branch_id"))) throw new ConflictException("El turno de esta venta no está abierto en su sede.");
        boolean manualMatch=Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM cash_movements WHERE branch_id=? AND source_module='CAJA_MANUAL' AND movement_type='INGRESO'
                    AND payment_receipt_id IS NULL AND (upper(trim(reference_id))=upper(?) OR upper(trim(reference_id))=upper(?))
                    AND NOT EXISTS(SELECT 1 FROM cash_movements r WHERE r.reverses_id=cash_movements.id))
                """,Boolean.class,order.get("branch_id"),orderId.toString(),order.get("order_number")));
        if(manualMatch)throw new ConflictException("Ya hay un movimiento manual referenciado a este pedido. Selecciónalo para vincularlo sin duplicar efectivo.");
        BigDecimal next=((BigDecimal)boxes.getFirst().get("expected_closing_pen")).add(amount);
        if(next.compareTo(new BigDecimal("9999999999.99"))>0)throw new ConflictException("El saldo requiere revisión antes de confirmar el efectivo.");
        String source="POS".equals(order.get("source"))?"POS_SANDBOX":"APP_ORDER_SANDBOX";
        jdbc.update("""
                INSERT INTO cash_movements(id,cash_register_id,branch_id,movement_type,source_module,amount_pen,payment_method,concept,reference_id,actor_email,payment_receipt_id)
                VALUES (?,?,?,'INGRESO',?,?,'EFECTIVO','Pago de pedido de prueba',?,?,?)
                """,UUID.randomUUID(),register,order.get("branch_id"),source,amount,orderId.toString(),actor,receipt);
        jdbc.update("UPDATE cash_registers SET expected_closing_pen=?,revision=revision+1 WHERE id=?",next,register);
    }

    /** Caller locks order first. Linking a declaration never changes cash balance. */
    public void linkManual(UUID receipt,Map<String,Object> order,UUID movement,String actor) {
        var receipts=jdbc.queryForList("SELECT * FROM order_payment_receipts WHERE id=? FOR UPDATE",receipt);
        if(receipts.size()!=1 || !"RECORDED".equals(receipts.getFirst().get("status")))throw new ConflictException("El registro de pago no permite vincular movimientos.");
        var row=receipts.getFirst();
        var prior=jdbc.queryForList("SELECT id FROM cash_movements WHERE payment_receipt_id=?",receipt);
        if(!prior.isEmpty()) {if(movement.equals(prior.getFirst().get("id")))return;throw new ConflictException("El pago ya tiene un movimiento vinculado.");}
        var target=jdbc.queryForList("SELECT cash_register_id FROM cash_movements WHERE id=? AND branch_id=?",movement,order.get("branch_id"));
        if(target.size()!=1)throw new ConflictException("Movimiento no disponible en esta sede.");
        UUID register=(UUID)target.getFirst().get("cash_register_id");
        var boxes=jdbc.queryForList("SELECT * FROM cash_registers WHERE id=? FOR UPDATE",register);
        if(boxes.size()!=1 || !"SANDBOX".equals(boxes.getFirst().get("payment_environment")) || !"ABIERTA".equals(boxes.getFirst().get("status"))
                || !order.get("branch_id").equals(boxes.getFirst().get("branch_id")) || !order.get("organization_id").equals(boxes.getFirst().get("organization_id")))
            throw new ConflictException("Selecciona un movimiento de un turno de prueba abierto de esta sede.");
        if("POS".equals(order.get("source")) && order.get("cash_register_id")!=null && !register.equals(order.get("cash_register_id")))
            throw new ConflictException("El movimiento debe pertenecer al turno asignado al pedido POS.");
        var rows=jdbc.queryForList("SELECT * FROM cash_movements WHERE id=? FOR UPDATE",movement);
        var original=rows.getFirst();
        if(!"CAJA_MANUAL".equals(original.get("source_module")) || !"INGRESO".equals(original.get("movement_type"))
                || !row.get("method").equals(original.get("payment_method")) || ((BigDecimal)row.get("amount_pen")).compareTo((BigDecimal)original.get("amount_pen"))!=0
                || original.get("payment_receipt_id")!=null || original.get("reverses_id")!=null
                || Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM cash_movements WHERE reverses_id=?)",Boolean.class,movement)))
            throw new ConflictException("El movimiento cambió o no coincide con medio, importe y origen manual. No se sumó otro ingreso.");
        String movementReference=original.get("reference_id")==null?"":original.get("reference_id").toString().trim();
        boolean orderReference=movementReference.equalsIgnoreCase(String.valueOf(order.get("order_number"))) || movementReference.equals(String.valueOf(row.get("order_id")));
        String referenceIdentity=hash("PROVIDER_VERIFIED".equals(row.get("proof"))?movementReference:movementReference.toUpperCase(Locale.ROOT));
        if(!movementReference.isBlank() && !orderReference && !referenceIdentity.equals(row.get("identity_hash")))
            throw new ConflictException("La referencia del movimiento corresponde a otra operación. No se vinculó solo por coincidir el importe.");
        jdbc.update("UPDATE cash_movements SET payment_receipt_id=? WHERE id=?",receipt,movement);
        jdbc.update("UPDATE cash_registers SET revision=revision+1 WHERE id=?",register);
        jdbc.update("UPDATE order_payment_receipts SET revision=revision+1 WHERE id=?",receipt);
        jdbc.update("INSERT INTO supplement_order_audit(id,order_id,action,actor,details,created_at_utc) VALUES (?,?,?,?,?,(CURRENT_TIMESTAMP AT TIME ZONE 'UTC'))",
                UUID.randomUUID(),row.get("order_id"),"PAYMENT_MOVEMENT_LINKED",actor,"Movimiento existente vinculado; efectivo sin incremento.");
    }

    private void validateExistingMovement(UUID receipt,UUID movement) {
        if(movement!=null && !Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM cash_movements WHERE id=? AND payment_receipt_id=?)",Boolean.class,movement,receipt)))
            throw new ConflictException("La confirmación anterior tiene otro movimiento. Consulta la conciliación.");
    }

    public void review(UUID orderId,String provider,String reference,String reason,BigDecimal refunded) {
        var rows=jdbc.queryForList("SELECT * FROM order_payment_receipts WHERE order_id=? FOR UPDATE",orderId);
        if(rows.isEmpty())return;
        var receipt=rows.getFirst();
        String normalized="MERCADOPAGO_SANDBOX".equals(provider) && !reference.startsWith("mp_test_")?"mp_test_"+reference:reference;
        boolean bound=provider.equals(receipt.get("provider")) && hash(normalized).equals(receipt.get("identity_hash"));
        BigDecimal current=(BigDecimal)receipt.get("refunded_pen"),observed=bound?refunded:null;
        if(observed!=null && (observed.signum()<0 || observed.scale()>2 || observed.compareTo((BigDecimal)receipt.get("amount_pen"))>0))
            throw new ConflictException("El importe de devolución observado requiere revisión.");
        int inserted=jdbc.update("INSERT INTO order_payment_receipt_reviews(id,receipt_id,observation_hash,reason,refunded_pen) VALUES (?,?,?,?,?) ON CONFLICT DO NOTHING",
                UUID.randomUUID(),receipt.get("id"),hash(provider+"|"+normalized+"|"+reason+"|"+(observed==null?"UNKNOWN":observed.toPlainString())),reason,observed);
        if(inserted==1){
            new OrderRefundLedger(jdbc).observe(receipt,observed,provider+"|"+normalized);
            jdbc.update("UPDATE order_payment_receipts SET status='REVIEW',refunded_pen=?,revision=revision+1 WHERE id=?",
                    observed==null?current:current.max(observed),receipt.get("id"));
        }
    }

    public static String method(String original) {
        return switch(original) {case "EFECTIVO_MOSTRADOR"->"EFECTIVO";case "TRANSFERENCIA_MANUAL"->"TRANSFERENCIA";
            case "YAPE","PLIN"->original;case "TARJETA_PASARELA"->"TARJETA";default->throw new ConflictException("Medio de pago no reconocido.");};
    }
    public void assertNotRecordedReference(UUID organization,UUID branch,String method,String reference) {
        if(reference==null || reference.isBlank())return;
        String raw=reference.trim(),identity=hash("TARJETA".equals(method)?raw:raw.toUpperCase(Locale.ROOT));
        boolean recorded=Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM order_payment_receipts r JOIN supplement_orders o ON o.id=r.order_id
                    WHERE r.organization_id=? AND (upper(o.order_number)=upper(?) OR o.id::text=?
                        OR (r.method=? AND r.identity_hash=?)))
                """,Boolean.class,organization,raw,raw,method,identity));
        if(recorded)throw new ConflictException("Ese pago ya tiene un registro. Consulta su conciliación; no registres otro ingreso manual.");
    }
    private static void exact(BigDecimal amount,BigDecimal expected) {
        if(amount==null || amount.signum()<=0 || amount.scale()>2 || expected.compareTo(amount)!=0)throw new ConflictException("Confirma el importe exacto del pedido con hasta dos decimales. El cambio no es otro ingreso.");
    }
    private static String reference(Object value) {
        String text=value==null?"":value.toString().trim();
        if(text.isBlank() || text.length()>100 || text.chars().anyMatch(Character::isISOControl))throw new ConflictException("Falta una referencia válida del pago verificado.");
        return text;
    }
    public static String hash(String value) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException("No se pudo identificar el pago.");}
    }
}
