package com.gymvip.service;

import com.gymvip.dto.SupplementOrderDtos.OrderDetailDto;
import com.gymvip.dto.SupplementOrderDtos.OrderItemDto;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** An internal, printable payment record. It cannot issue or simulate a SUNAT tax document. */
@Service
@Transactional(readOnly=true)
public class SupplementOrderDocumentService {
    public record PaymentReceipt(UUID orderId,String orderNumber,String organizationName,String organizationTaxId,
            String branchName,String branchAddress,String customerName,String customerDocumentMasked,
            String verifiedAtUtc,String paymentMethod,String paymentReference,String paymentStatus,
            BigDecimal subtotalPen,BigDecimal discountPen,BigDecimal totalPen,BigDecimal verifiedAmountPen,
            boolean financialReviewRequired,String pickupStatus,String fiscalStatus,String disclaimer,List<OrderItemDto> items,String paymentEnvironment) {}
    private final SupplementOrderService orders;
    private final JdbcTemplate jdbc;
    public SupplementOrderDocumentService(SupplementOrderService orders,JdbcTemplate jdbc) {
        this.orders=orders;this.jdbc=jdbc;
    }
    public PaymentReceipt ownReceipt(String email,UUID orderId) {
        return receipt(orders.getOrderForClient(email,orderId));
    }
    /** The staff controller must resolve OrderScopeGuard before calling this method. */
    public PaymentReceipt staffReceipt(UUID orderId) { return receipt(orders.getOrderById(orderId)); }

    private PaymentReceipt receipt(OrderDetailDto order) {
        if(order.verifiedAtUtc()==null || order.verifiedAmountPen()==null || order.verifiedAmountPen().signum()<=0)
            throw new ConflictException("La constancia estará disponible después de verificar el pago.");
        var rows=jdbc.query("""
            SELECT g.name,g.tax_id,b.name,b.address,o.financial_review_required
            FROM supplement_orders o JOIN branches b ON b.id=o.branch_id
            JOIN organizations g ON g.id=b.organization_id WHERE o.id=?
            """,(r,n)->new PaymentReceipt(order.id(),order.orderNumber(),r.getString(1),r.getString(2),r.getString(3),r.getString(4),
                order.clientName(),order.clientDocumentMasked(),order.verifiedAtUtc(),order.paymentMethod(),order.paymentReference(),
                order.paymentStatus(),order.subtotalPen(),order.discountPen(),order.totalPen(),order.verifiedAmountPen(),r.getBoolean(5),
                order.fulfillmentStatus(),"NOT_ISSUED","Constancia interna. No es boleta ni factura electrónica SUNAT. El ticket de recojo se consulta por separado.",order.items(),order.paymentEnvironment()),order.id());
        if(rows.size()!=1)throw new ResourceNotFoundException("No se encontró la empresa y sede del pedido. Solicita revisión al gimnasio.");
        return rows.getFirst();
    }
    /** Escape all user-controlled content before rendering an offline printable download. */
    public static String printable(PaymentReceipt receipt) {
        StringBuilder items=new StringBuilder();
        for(var item:receipt.items())items.append("<tr><td>").append(escape(item.productName())).append("</td><td>")
            .append(item.quantity()).append("</td><td>S/ ").append(item.lineTotalPen().toPlainString()).append("</td></tr>");
        return "<!doctype html><html lang=\"es\"><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
            +"<title>Constancia interna</title><style>body{font:16px system-ui;max-width:800px;margin:32px auto;padding:16px;color:#17202a}"
            +"table{width:100%;border-collapse:collapse}td,th{text-align:left;padding:12px;border-bottom:1px solid #ccc}section{margin:24px 0}small{display:block;margin:16px 0}</style>"
            +"<h1>Constancia interna de pago</h1><p>Entorno: "+escape(receipt.paymentEnvironment())+"</p><p>"+escape(receipt.disclaimer())+"</p><section><h2>"+escape(receipt.organizationName())+"</h2>"
            +"<p>RUC: "+escape(receipt.organizationTaxId())+" · Sede: "+escape(receipt.branchName())+"</p><p>"+escape(receipt.branchAddress())+"</p></section>"
            +"<p>Pedido: "+escape(receipt.orderNumber())+"</p><p>Cliente: "+escape(receipt.customerName())+" · "+escape(receipt.customerDocumentMasked())+"</p>"
            +"<p>Pago verificado: "+escape(receipt.verifiedAtUtc())+" · Estado actual: "+escape(receipt.paymentStatus())+"</p>"
            +"<p>Método: "+escape(receipt.paymentMethod())+" · Referencia: "+escape(receipt.paymentReference())+"</p>"
            +"<table><thead><tr><th>Producto</th><th>Cantidad</th><th>Importe</th></tr></thead><tbody>"+items+"</tbody></table>"
            +"<p>Subtotal: S/ "+receipt.subtotalPen().toPlainString()+" · Descuento: S/ "+receipt.discountPen().toPlainString()+"</p>"
            +"<p>Total: S/ "+receipt.totalPen().toPlainString()+" · Cobrado y verificado: S/ "+receipt.verifiedAmountPen().toPlainString()+"</p>"
            +"<p>Recojo: "+escape(receipt.pickupStatus())+" · Revisión financiera: "+(receipt.financialReviewRequired()?"Requerida":"Sin bloqueo registrado")+"</p>"
            +"<small>Comprobante tributario: NO EMITIDO (NOT_ISSUED). Este documento no acredita emisión ni aceptación de SUNAT.</small></html>";
    }
    private static String escape(String value) {
        if(value==null)return "No registrado";
        return value.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;");
    }
}
