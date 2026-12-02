package com.gymvip.integration;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Interfaz formal para pasarelas de pago de comercio electrónico en Perú.
 * Desacopla la lógica de negocio de los proveedores externos (Izipay, Niubiz, Culqi, Mercado Pago).
 * En la fase inicial opera con verificación manual auditada en recepción.
 */
public interface PaymentGatewayProvider {

    String getProviderName();

    boolean isAutomated();

    PaymentVerificationResult verifyPayment(String transactionReference, BigDecimal expectedAmountPen);

    /** Hosted capabilities are optional; manual verification never gains them. */
    default boolean configured(UUID organizationId) { return false; }
    default HostedCheckout createCheckout(UUID organizationId, UUID operationId, BigDecimal amountPen, Instant expiresAt) {
        throw new IllegalStateException("El proveedor no admite checkout administrado.");
    }
    default HostedPayment lookupCheckoutPayment(UUID organizationId,String paymentId) {
        throw new IllegalStateException("El proveedor no admite conciliación automática.");
    }
    default boolean validWebhook(UUID organizationId,String paymentId,String requestId,String signature,Instant now) { return false; }
    default void cancelCheckout(UUID organizationId,String orderId,UUID requestId) { throw new IllegalStateException("Cancelacion no soportada."); }
    default void refundCheckout(UUID organizationId,String orderId,UUID requestId) { throw new IllegalStateException("Reembolso no soportado."); }
    record HostedCheckout(String id,String url) {}
    record HostedPayment(String id,UUID operationId,BigDecimal amountPen,String currency,String status,
                         BigDecimal refundedAmountPen,BigDecimal gatewayFeePen,BigDecimal merchantNetPen,String checkoutUrl) {
        public HostedPayment(String id,UUID operationId,BigDecimal amountPen,String currency,String status,
                BigDecimal refundedAmountPen,BigDecimal gatewayFeePen,BigDecimal merchantNetPen) {
            this(id,operationId,amountPen,currency,status,refundedAmountPen,gatewayFeePen,merchantNetPen,null);
        }
    }

    record PaymentVerificationResult(
            boolean isSuccessful,
            boolean isPending,
            String gatewayTransactionId,
            BigDecimal confirmedAmountPen,
            String message
    ) {}
}
