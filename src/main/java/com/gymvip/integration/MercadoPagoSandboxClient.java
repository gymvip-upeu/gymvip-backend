package com.gymvip.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/** A test merchant is selected by the server's organization, never by a browser token. */
@Component
public class MercadoPagoSandboxClient implements PaymentGatewayProvider {
    private record Credential(String accessToken,String collectorId,String webhookSecret) {
        @Override public String toString(){return "MercadoPagoCredential[REDACTED]";}
    }
    private final RestClient client;
    private final Map<UUID,Credential> credentials;
    private final boolean enabled;
    private final String returnUrl,webhookBaseUrl;
    @Autowired
    public MercadoPagoSandboxClient(RestClient.Builder builder,ObjectMapper mapper,
            @Value("${MERCADOPAGO_SANDBOX_ENABLED:false}") boolean enabled,
            @Value("${MERCADOPAGO_SANDBOX_CREDENTIALS_BASE64:}") String encoded,
            @Value("${MERCADOPAGO_RETURN_URL:}") String returnUrl,
            @Value("${MERCADOPAGO_WEBHOOK_BASE_URL:}") String webhookBaseUrl) {
        this(transport(builder),mapper,enabled,encoded,returnUrl,webhookBaseUrl);
    }
    public MercadoPagoSandboxClient(RestClient client,ObjectMapper mapper,boolean enabled,String encoded,String returnUrl,String webhookBaseUrl) {
        this.client=client;this.enabled=enabled;this.returnUrl=returnUrl;this.webhookBaseUrl=webhookBaseUrl;
        this.credentials=parseCredentials(mapper,encoded);
    }
    private static RestClient transport(RestClient.Builder builder) {
        var factory=new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build());
        factory.setReadTimeout(Duration.ofSeconds(8));
        return builder.clone().baseUrl("https://api.mercadopago.com").requestFactory(factory).build();
    }
    private static Map<UUID,Credential> parseCredentials(ObjectMapper mapper,String encoded) {
        if(encoded==null || encoded.isBlank())return Map.of();
        try {
            if(encoded.length()>65536)throw new IllegalArgumentException();
            JsonNode root=mapper.readTree(Base64.getDecoder().decode(encoded));
            if(!root.isObject() || root.size()>64)throw new IllegalArgumentException();
            var result=new HashMap<UUID,Credential>();
            for(var entries=root.fields();entries.hasNext();) {
                var entry=entries.next();UUID organization=UUID.fromString(entry.getKey());JsonNode config=entry.getValue();
                if(!config.isObject() || config.size()!=3)throw new IllegalArgumentException();
                String token=config.path("accessToken").asText(),collector=config.path("collectorId").asText(),secret=config.path("webhookSecret").asText();
                MercadoPagoSandboxPolicy.requireTestToken(token);
                if(!collector.matches("[1-9][0-9]{0,19}") || !secret.matches("[A-Za-z0-9_-]{16,255}"))throw new IllegalArgumentException();
                result.put(organization,new Credential(token,collector,secret));
            }
            return Map.copyOf(result);
        }catch(Exception invalid){return Map.of();} // Disabled capability; never leak a private configuration error.
    }
    @Override public String getProviderName(){return "MERCADOPAGO_SANDBOX";}
    @Override public boolean isAutomated(){return true;}
    @Override public boolean configured(UUID organizationId) {
        if(!enabled || organizationId==null || !credentials.containsKey(organizationId))return false;
        try {
            URI back=MercadoPagoSandboxPolicy.secureUri(returnUrl),base=MercadoPagoSandboxPolicy.secureUri(webhookBaseUrl);
            return back.getQuery()==null && base.getQuery()==null && (base.getPath().isEmpty() || base.getPath().equals("/"));
        }catch(IllegalArgumentException invalid){return false;}
    }
    private Credential credential(UUID organizationId) {
        if(!configured(organizationId))throw new IllegalStateException("Mercado Pago sandbox no está configurado para esta empresa.");
        return credentials.get(organizationId);
    }
    @Override public PaymentVerificationResult verifyPayment(String reference,BigDecimal amount) {
        return new PaymentVerificationResult(false,false,null,null,"La conciliación requiere empresa y un pago consultado en el servidor.");
    }
    @Override public HostedCheckout createCheckout(UUID organizationId,UUID operationId,BigDecimal amountPen,Instant expiresAt) {
        Credential credential=credential(organizationId);
        requireTestMerchant(credential);
        if(operationId==null || amountPen==null || amountPen.signum()<=0 || amountPen.compareTo(new BigDecimal("9999999.99"))>0
                || expiresAt==null)throw new IllegalArgumentException("Solicitud de pago invalida.");
        BigDecimal amount=amountPen.setScale(2,RoundingMode.UNNECESSARY);
        long lifetime=Duration.between(Instant.now(),expiresAt).toSeconds();
        if(lifetime<60 || lifetime>3600)throw new IllegalArgumentException("Vigencia de checkout invalida.");
        JsonNode body;
        try {
            body=client.post().uri("/v1/orders").header("Authorization","Bearer "+credential.accessToken())
                .header("X-Idempotency-Key",operationId.toString()).contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("type","online","processing_mode","manual","total_amount",amount.toPlainString(),
                    "external_reference",operationId.toString(),"expiration_time",Duration.ofSeconds(lifetime).toString(),
                    "items",List.of(Map.of("title","Pedido GYM VIP SANDBOX","quantity",1,"unit_price",amount.toPlainString())),
                    "config",Map.of("online",Map.of("success_url",returnUrl,"pending_url",returnUrl,"failure_url",returnUrl))))
                .retrieve().body(JsonNode.class);
        }catch(Exception unknown){throw new IllegalStateException("Resultado de Orders incierto. Revisa el mismo pedido antes de reintentar.");}
        if(body==null)throw invalidResponse();
        String id=body.path("id").asText(),url=body.path("checkout_url").asText();
        requireOrderIdentity(body,credential,id);
        if(!operationId.toString().equals(body.path("external_reference").asText()) || money(body.path("total_amount")).compareTo(amount)!=0)
            throw invalidResponse();
        return new HostedCheckout(id,validatedCheckoutUrl(id,url));
    }
    private static String validatedCheckoutUrl(String id,String url) {
        try {
            URI target=MercadoPagoSandboxPolicy.requireCheckoutUrl(url);
            var refs=Arrays.stream(Optional.ofNullable(target.getRawQuery()).orElse("").split("&"))
                .map(part->part.split("=",2)).filter(pair->pair.length==2&&pair[0].equals("order_id"))
                .map(pair->URLDecoder.decode(pair[1],StandardCharsets.UTF_8)).toList();
            if(refs.size()!=1 || !id.equals(refs.getFirst()))throw invalidResponse();
            return url;
        }catch(RuntimeException invalid){throw invalidResponse();}
    }
    private static void requireOrderIdentity(JsonNode data,Credential credential,String id) {
        if(!MercadoPagoSandboxPolicy.testOrderId(id) || !id.equals(data.path("id").asText())
                || !"online".equals(data.path("type").asText()) || !"manual".equals(data.path("processing_mode").asText())
                || !credential.collectorId().equals(data.path("user_id").asText()) || !"PER".equals(data.path("country_code").asText())
                || !"PEN".equals(data.path("currency").asText()) || (data.has("live_mode") && (!data.path("live_mode").isBoolean() || data.path("live_mode").asBoolean())))
            throw invalidResponse();
    }
    /** A flag and token prefix cannot prove sandbox. No checkout is created for a real seller. */
    private void requireTestMerchant(Credential credential) {
        JsonNode merchant;
        try {
            merchant=client.get().uri("https://api.mercadolibre.com/users/me")
                .header("Authorization","Bearer "+credential.accessToken()).retrieve().body(JsonNode.class);
        }catch(Exception unavailable){throw new IllegalStateException("No se pudo verificar la cuenta vendedora de prueba.");}
        boolean test=false;
        if(merchant!=null && merchant.path("tags").isArray()) {
            for(JsonNode tag:merchant.path("tags"))if("test_user".equals(tag.asText()))test=true;
        }
        if(merchant==null || !test || !"MPE".equals(merchant.path("site_id").asText())
                || !credential.collectorId().equals(merchant.path("id").asText()))throw invalidResponse();
    }
    @Override public boolean validWebhook(UUID organizationId,String paymentId,String requestId,String signature,Instant now) {
        return configured(organizationId) && MercadoPagoSandboxPolicy.validSignature(paymentId,requestId,signature,credential(organizationId).webhookSecret(),now);
    }
    @Override public HostedPayment lookupCheckoutPayment(UUID organizationId,String orderId) {
        Credential credential=credential(organizationId);
        if(!MercadoPagoSandboxPolicy.testOrderId(orderId))throw new IllegalArgumentException("Referencia Orders de prueba invalida.");
        requireTestMerchant(credential);
        JsonNode data;
        try { data=client.get().uri("/v1/orders/{id}",orderId).header("Authorization","Bearer "+credential.accessToken()).retrieve().body(JsonNode.class); }
        catch(Exception unavailable){throw new IllegalStateException("No se pudo conciliar la order con el proveedor de prueba.");}
        try {
            if(data==null)throw invalidResponse();requireOrderIdentity(data,credential,orderId);
            UUID operation=UUID.fromString(data.path("external_reference").asText());
            String status=data.path("status").asText(),detail=data.path("status_detail").asText();
            if(!status.matches("[a-z_]{1,40}"))throw invalidResponse();
            // "approved" is our internal verified result, not an Orders gateway state.
            if("approved".equals(status))throw invalidResponse();
            JsonNode transactions=data.path("transactions"),paidTotal=data.path("total_paid_amount");
            boolean noPaymentActivity=transactions.isMissingNode() || transactions.isNull()
                    || transactions.isObject() && transactions.isEmpty();
            // Orders omits the paid total before any transaction exists. This is
            // only an unpaid lifecycle snapshot, never evidence of accreditation.
            BigDecimal paid=paidTotal.isMissingNode() && noPaymentActivity
                    && Set.of("created","canceled","expired").contains(status)
                    ? BigDecimal.ZERO.setScale(2) : money(paidTotal);
            BigDecimal amount=money(data.path("total_amount"));
            if(amount.signum()<=0 || paid.signum()<0 || paid.compareTo(amount)>0)throw invalidResponse();
            BigDecimal refunded=BigDecimal.ZERO.setScale(2);
            if(data.path("transactions").path("refunds").isArray())for(JsonNode refund:data.path("transactions").path("refunds")) {
                if("processed".equals(refund.path("status").asText()))refunded=refunded.add(money(refund.path("amount")));
            }
            if(refunded.signum()<0 || refunded.compareTo(amount)>0)throw invalidResponse();
            boolean dispute=data.path("transactions").path("chargebacks").isArray() && !data.path("transactions").path("chargebacks").isEmpty();
            if("refunded".equals(status))refunded=amount;
            else if(dispute || "partially_refunded".equals(detail))status="in_mediation";
            else if("processed".equals(status) && "accredited".equals(detail)) {
                var payments=data.path("transactions").path("payments");
                if(paid.compareTo(amount)!=0 || !payments.isArray() || payments.size()!=1
                        || !"processed".equals(payments.get(0).path("status").asText())
                        || !"accredited".equals(payments.get(0).path("status_detail").asText())
                        || money(payments.get(0).path("paid_amount")).compareTo(amount)!=0)throw invalidResponse();
                status="approved";
            }
            String url=data.path("checkout_url").asText("");
            return new HostedPayment(orderId,operation,amount,"PEN",status,refunded,null,null,
                    url.isBlank()?null:validatedCheckoutUrl(orderId,url));
        }catch(RuntimeException invalid){throw invalidResponse();}
    }
    /** Full-order sandbox actions only. Never dispatch a real seller or a production ORD identifier. */
    @Override public void cancelCheckout(UUID organizationId,String orderId,UUID requestId) { orderAction(organizationId,orderId,requestId,"cancel"); }
    @Override public void refundCheckout(UUID organizationId,String orderId,UUID requestId) { orderAction(organizationId,orderId,requestId,"refund"); }
    private void orderAction(UUID organizationId,String orderId,UUID requestId,String action) {
        Credential credential=credential(organizationId);
        if(!MercadoPagoSandboxPolicy.testOrderId(orderId) || requestId==null)throw new IllegalArgumentException("Operacion de prueba invalida.");
        requireTestMerchant(credential);
        try {
            client.post().uri("/v1/orders/{id}/{action}",orderId,action).header("Authorization","Bearer "+credential.accessToken())
                .header("X-Idempotency-Key",requestId.toString()).retrieve().toBodilessEntity();
        }catch(Exception unknown){throw new IllegalStateException("Resultado de la operacion incierto. Concilia la misma order.");}
    }
    private static BigDecimal money(JsonNode number) {
        if(number.isTextual() && number.asText().matches("[0-9]{1,9}(\\.[0-9]{1,2})?"))return new BigDecimal(number.asText()).setScale(2,RoundingMode.UNNECESSARY);
        if(!number.isNumber())throw invalidResponse();
        return number.decimalValue().setScale(2,RoundingMode.UNNECESSARY);
    }
    private static IllegalStateException invalidResponse(){return new IllegalStateException("La respuesta de pago no corresponde al comercio y ambiente de prueba autorizados.");}
}
