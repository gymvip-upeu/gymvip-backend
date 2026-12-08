package com.gymvip.service;

import org.springframework.jdbc.core.JdbcTemplate;
import com.gymvip.exception.ConflictException;
import java.math.BigDecimal;
import java.util.*;

/** Only called after the existing adapter has verified the provider identity. No external effects. */
public final class OrderRefundLedger {
    private final JdbcTemplate jdbc;
    public OrderRefundLedger(JdbcTemplate jdbc){this.jdbc=jdbc;}
    public void observe(Map<String,Object> receipt,BigDecimal observed,String identity){
        BigDecimal current=(BigDecimal)receipt.get("refunded_pen");
        if(observed==null || observed.compareTo(current)<=0 || !"PROVIDER_VERIFIED".equals(receipt.get("proof")))return;
        UUID refund=UUID.randomUUID();
        jdbc.update("""
                INSERT INTO order_payment_refunds(id,receipt_id,organization_id,branch_id,proof,method,identity_hash,reference_masked,
                    amount_pen,observed_total_pen,reason,recorded_by)
                VALUES (?,?,?,?,'PROVIDER_OBSERVED',?,?,?,?,?,'Devolución acumulada observada por el proveedor',?)
                """,refund,receipt.get("id"),receipt.get("organization_id"),receipt.get("branch_id"),receipt.get("method"),
                OrderPaymentLedger.hash(identity+"|REFUND|"+observed.setScale(2).toPlainString()),receipt.get("reference_masked"),observed.subtract(current),observed,receipt.get("provider"));
        notifyRefund(jdbc,(UUID)receipt.get("order_id"),refund);
    }
    public void assertNotRecorded(UUID organization,String method,String reference){
        if(reference==null || reference.isBlank())return;
        String raw=reference.trim(),identity=OrderPaymentLedger.hash("MANUAL_REFUND:"+method+":"+raw.toUpperCase(Locale.ROOT));
        if(Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM order_payment_refunds f JOIN order_payment_receipts r ON r.id=f.receipt_id
                  JOIN supplement_orders o ON o.id=r.order_id WHERE f.organization_id=?
                    AND (upper(o.order_number)=upper(?) OR o.id::text=? OR (f.method=? AND f.identity_hash=?)))
                """,Boolean.class,organization,raw,raw,method,identity)))throw new ConflictException("La devolución ya está registrada. Consulta su detalle; no anotes otro egreso manual.");
    }
    public static void notifyRefund(JdbcTemplate jdbc,UUID orderId,UUID refund){
        jdbc.update("""
                INSERT INTO notification_outbox(id,idempotency_key,channel,recipient,title,payload,status)
                SELECT ?,?,'PUSH',o.client_id::text,'Actualización de devolución',
                  'Se registró una devolución de tu pedido. Consulta su estado; la entrega e inventario conservan su revisión.','PENDING'
                FROM supplement_orders o WHERE o.id=? ON CONFLICT(idempotency_key) DO NOTHING
                """,UUID.randomUUID(),"order_refund_"+refund,orderId);
    }
}
