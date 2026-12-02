package com.gymvip.service;

import com.gymvip.integration.CulqiClient;
import com.gymvip.integration.MercadoPagoSandboxClient;
import com.gymvip.integration.PaymentGatewayProvider;
import com.gymvip.repository.MemberSupplementStock;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.dto.SupplementOrderDtos.CheckoutRequest;
import com.gymvip.service.SupplementOrderService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class SupplementPaymentLinkService {
    public record LinkStatus(UUID id, UUID orderId, BigDecimal amountPen, String status,
                             String url, Instant expiresAt,String provider) {
        public LinkStatus(UUID id,UUID orderId,BigDecimal amountPen,String status,String url,Instant expiresAt) {
            this(id,orderId,amountPen,status,url,expiresAt,"CULQI");
        }
        @com.fasterxml.jackson.annotation.JsonProperty("paymentEnvironment")
        public String paymentEnvironment() { return "MERCADOPAGO_SANDBOX".equals(provider)?"SANDBOX":"NOT_CLASSIFIED"; }
    }
    private record MpPrepared(LinkStatus link,UUID organizationId,boolean create) {}
    private static final String MP="MERCADOPAGO_SANDBOX";
    public record SandboxAction(UUID id,String kind,String status,String paymentEnvironment) {}
    private record Command(SandboxAction state,UUID organization,UUID orderId,String providerId,boolean created) {}
    private record Pending(UUID id, UUID orderId, BigDecimal amountPen, String status, Instant expiresAt) {}
    private record OrderState(String orderStatus, String paymentStatus, String paymentMethod,
                              BigDecimal totalPen, boolean stockReleased, Instant reserveUntil) {}

    private final JdbcTemplate jdbc;
    private final SupplementOrderService orders;
    private final CulqiClient culqi;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final TransactionTemplate transactions;
    private final PaymentGatewayProvider mercadoPago;

    public SupplementPaymentLinkService(JdbcTemplate jdbc, SupplementOrderService orders, CulqiClient culqi,
                                        ObjectMapper mapper, Clock clock, TransactionTemplate transactions) {
        this(jdbc,orders,culqi,mapper,clock,transactions,null);
    }
    @Autowired
    public SupplementPaymentLinkService(JdbcTemplate jdbc, SupplementOrderService orders, CulqiClient culqi,
            ObjectMapper mapper,Clock clock,TransactionTemplate transactions,MercadoPagoSandboxClient mercadoPago) {
        this.jdbc = jdbc;
        this.orders = orders;
        this.culqi = culqi;
        this.mapper = mapper;
        this.clock = clock;
        this.transactions = transactions;
        this.mercadoPago=mercadoPago;
    }

    @Transactional
    public LinkStatus create(UUID orderId, String memberEmail) {
        if (!culqi.configured()) throw new IllegalStateException("Culqi de prueba no está configurado en el backend.");
        var ownedOrder = orders.getOrderForClient(memberEmail, orderId);
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", rs -> {}, orderId.toString());
        var existing = jdbc.query("SELECT id FROM supplement_payment_links WHERE order_id=?",
                (rs, ignored) -> rs.getObject(1, UUID.class), orderId);
        if (!existing.isEmpty()) return status(existing.getFirst(), memberEmail);
        if (!"TARJETA_PASARELA".equals(ownedOrder.paymentMethod()) ||
                !"PENDIENTE".equals(ownedOrder.paymentStatus()) || !ownedOrder.stockReserved())
            throw new ConflictException("Este pedido no admite un enlace de pago digital.");
        Instant reserveUntil = Instant.parse(ownedOrder.reservationExpiresAtUtc());
        Instant expiresAt = clock.instant().plusSeconds(25 * 60);
        if (expiresAt.isAfter(reserveUntil.minusSeconds(30))) expiresAt = reserveUntil.minusSeconds(30);
        if (!expiresAt.isAfter(clock.instant().plusSeconds(60)))
            throw new ConflictException("La reserva está por vencer. Cree un pedido nuevo.");

        UUID id = UUID.randomUUID();
        JsonNode link = culqi.createLink(id, ownedOrder.totalPen(), expiresAt, "Suplementos GYM VIP");
        String providerId = link == null ? "" : link.path("id").asText();
        String url = link == null ? "" : link.path("url").asText();
        URI uri = URI.create(url);
        String host = uri.getHost();
        if (!providerId.startsWith("link_") || !"https".equals(uri.getScheme()) || host == null ||
                !(host.equals("culqi.com") || host.endsWith(".culqi.com")))
            throw new IllegalStateException("Culqi devolvió un enlace inválido.");
        jdbc.update("""
            INSERT INTO supplement_payment_links(id,order_id,amount_pen,provider_link_id,provider_url,status,expires_at_utc)
            VALUES (?,?,?,?,?,'PENDING',?)
        """, id, orderId, ownedOrder.totalPen(), providerId, url, expiresAt);
        return new LinkStatus(id, orderId, ownedOrder.totalPen(), "PENDING", url, expiresAt);
    }

    @Transactional
    public LinkStatus checkoutDigital(String memberEmail, String notes, String idempotencyKey) {
        if (!culqi.configured()) throw new IllegalStateException("Culqi de prueba no está configurado en el backend.");
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 120)
            throw new IllegalArgumentException("La clave de idempotencia es obligatoria.");
        var order = orders.checkout(memberEmail, new CheckoutRequest("TARJETA_PASARELA", notes, idempotencyKey));
        return create(order.id(), memberEmail);
    }

    public boolean available() { return culqi.configured(); }

    public LinkStatus status(UUID linkId, String memberEmail) {
        LinkStatus result = readStatus(linkId);
        orders.getOrderForClient(memberEmail, result.orderId());
        return result;
    }

    public LinkStatus statusForStaff(UUID orderId) {
        orders.getOrderById(orderId);
        UUID linkId = jdbc.query("SELECT id FROM supplement_payment_links WHERE order_id=?",
                (rs, ignored) -> rs.getObject(1, UUID.class), orderId).stream().findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Este pedido aún no tiene enlace de pago."));
        return readStatus(linkId);
    }

    private LinkStatus readStatus(UUID linkId) {
        LinkStatus result = loadStatus(linkId);
        if ("PENDING".equals(result.status()) && !result.expiresAt().isAfter(clock.instant())) {
            int expired = jdbc.update("UPDATE supplement_payment_links SET status='EXPIRED',updated_at_utc=CURRENT_TIMESTAMP WHERE id=? AND status='PENDING'", linkId);
            if (expired == 1)
                return new LinkStatus(result.id(), result.orderId(), result.amountPen(), "EXPIRED", result.url(), result.expiresAt(),result.provider());
            return loadStatus(linkId);
        }
        return result;
    }

    private LinkStatus loadStatus(UUID linkId) {
        LinkStatus result = jdbc.query("""
            SELECT id,order_id,amount_pen,status,provider_url,expires_at_utc,provider
            FROM supplement_payment_links WHERE id=?
        """, (rs, ignored) -> new LinkStatus(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getBigDecimal(3), rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant(),rs.getString(7)), linkId)
                .stream().findFirst().orElseThrow(() -> new ResourceNotFoundException("Enlace no encontrado."));
        return result;
    }

    public LinkStatus statusForOrder(UUID orderId, String memberEmail) {
        orders.getOrderForClient(memberEmail, orderId);
        UUID linkId = jdbc.query("SELECT id FROM supplement_payment_links WHERE order_id=?",
                (rs, ignored) -> rs.getObject(1, UUID.class), orderId).stream().findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Este pedido aún no tiene enlace de pago."));
        return status(linkId, memberEmail);
    }

    /** The webhook is untrusted. Only provider-confirmed charge details can authorize an order. */
    public void processEvent(String eventId) throws Exception {
        if (eventId == null || !eventId.matches("evt_[A-Za-z0-9_]{8,80}"))
            throw new IllegalArgumentException("Identificador de evento inválido.");
        JsonNode event = culqi.event(eventId);
        if (event == null || !eventId.equals(event.path("id").asText())) throw new IllegalArgumentException("Evento Culqi inválido.");
        if (!"charge.creation.succeeded".equals(event.path("type").asText())) return;
        JsonNode data = event.path("data");
        if (data.isTextual()) data = mapper.readTree(data.asText());
        String chargeId = data.path("id").asText();
        if (!chargeId.startsWith("chr_")) throw new IllegalArgumentException("Cargo Culqi inválido.");
        JsonNode charge = culqi.charge(chargeId);
        if (charge == null || !chargeId.equals(charge.path("id").asText())) throw new IllegalArgumentException("Cargo no confirmado por Culqi.");
        if (!"venta_exitosa".equals(charge.path("response_code").asText())) return;
        String providerLinkId = firstNonBlank(charge.path("link_id").asText(""),
                charge.path("metadata").path("link_id").asText(""), data.path("link_id").asText(""));
        String description = charge.path("description").asText("");
        List<Pending> matches = jdbc.query("""
            SELECT id,order_id,amount_pen,status,expires_at_utc FROM supplement_payment_links
            WHERE provider='CULQI' AND (provider_link_id=? OR ? LIKE '%' || id::text || '%')
        """, (rs, ignored) -> new Pending(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getBigDecimal(3), rs.getString(4), rs.getTimestamp(5).toInstant()), providerLinkId, description);
        if (matches.size() != 1) return;
        Pending match = matches.getFirst();
        if (!"PEN".equals(charge.path("currency_code").asText()) ||
                charge.path("amount").asInt(-1) != match.amountPen().movePointRight(2).intValueExact()) return;
        transactions.executeWithoutResult(ignored -> finalizeVerified(match.id(), chargeId));
    }

    public void finalizeVerified(UUID linkId, String chargeId) {
        Pending link = jdbc.query("""
            SELECT id,order_id,amount_pen,status,expires_at_utc FROM supplement_payment_links WHERE id=? AND provider='CULQI' FOR UPDATE
        """, (rs, ignored) -> new Pending(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getBigDecimal(3), rs.getString(4), rs.getTimestamp(5).toInstant()), linkId)
                .stream().findFirst().orElseThrow(() -> new ResourceNotFoundException("Enlace no encontrado."));
        if ("PAID".equals(link.status())) return;
        if (!"PENDING".equals(link.status()) || !link.expiresAt().isAfter(clock.instant())) {
            markReview(linkId, chargeId);
            return;
        }
        List<OrderState> ordersToCheck = jdbc.query("""
            SELECT order_status,payment_status,payment_method,total_pen,stock_released,reservation_expires_at_utc
            FROM supplement_orders WHERE id=? FOR UPDATE
        """, (rs, ignored) -> new OrderState(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getBigDecimal(4), rs.getBoolean(5), rs.getTimestamp(6).toInstant()), link.orderId());
        if (ordersToCheck.isEmpty() || !"PENDIENTE_PAGO".equals(ordersToCheck.getFirst().orderStatus()) ||
                !"PENDIENTE".equals(ordersToCheck.getFirst().paymentStatus()) ||
                !"TARJETA_PASARELA".equals(ordersToCheck.getFirst().paymentMethod()) ||
                ordersToCheck.getFirst().stockReleased() ||
                !ordersToCheck.getFirst().reserveUntil().isAfter(clock.instant()) ||
                ordersToCheck.getFirst().totalPen().compareTo(link.amountPen()) != 0) {
            markReview(linkId, chargeId);
            return;
        }
        orders.confirmCulqiPayment(link.orderId(), link.amountPen(), chargeId);
        jdbc.update("""
            UPDATE supplement_payment_links SET status='PAID',provider_transaction_id=?,updated_at_utc=CURRENT_TIMESTAMP WHERE id=?
        """, chargeId, linkId);
    }

    private void markReview(UUID id, String chargeId) {
        jdbc.update("""
            UPDATE supplement_payment_links SET status='REVIEW',provider_transaction_id=?,updated_at_utc=CURRENT_TIMESTAMP WHERE id=?
        """, chargeId, id);
    }

    private String firstNonBlank(String... values) {
        for (String value : values) if (value != null && !value.isBlank()) return value;
        return "";
    }

    /** Capability only: it does not prove provider authentication or an actual payment. */
    public boolean mercadoPagoAvailable(String memberEmail) {
        if(mercadoPago==null)return false;
        try {
            UUID branch=MemberSupplementStock.forAccount(jdbc,memberEmail).branchId();
            UUID organization=jdbc.queryForObject("SELECT organization_id FROM branches WHERE id=? AND status='ACTIVO'",UUID.class,branch);
            return mercadoPago.configured(organization);
        }catch(RuntimeException unavailable){return false;}
    }

    /** Reserve and persist the attempt first; an uncertain remote result cannot create a second attempt on retry. */
    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    public LinkStatus checkoutMercadoPagoSandbox(String memberEmail,String notes,String idempotencyKey) {
        if(!mercadoPagoAvailable(memberEmail))throw new IllegalStateException("Mercado Pago sandbox no está configurado para tu empresa.");
        if(idempotencyKey==null || idempotencyKey.isBlank() || idempotencyKey.length()>120)throw new IllegalArgumentException("La clave de idempotencia es obligatoria.");
        MpPrepared prepared=transactions.execute(ignored->{
            var order=orders.checkout(memberEmail,new CheckoutRequest("TARJETA_PASARELA",notes,idempotencyKey));
            return prepareMercadoPago(order.id(),memberEmail);
        });
        return sendMercadoPago(prepared,memberEmail);
    }

    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    public LinkStatus createMercadoPagoSandbox(UUID orderId,String memberEmail) {
        return sendMercadoPago(transactions.execute(ignored->prepareMercadoPago(orderId,memberEmail)),memberEmail);
    }

    private MpPrepared prepareMercadoPago(UUID orderId,String memberEmail) {
        orders.getOrderForClient(memberEmail,orderId);
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",rs->{},orderId.toString());
        var existing=jdbc.query("SELECT id FROM supplement_payment_links WHERE order_id=?",(rs,n)->rs.getObject(1,UUID.class),orderId);
        if(!existing.isEmpty()) {
            var link=status(existing.getFirst(),memberEmail);
            if(!MP.equals(link.provider()))throw new ConflictException("El pedido ya tiene otro proveedor de pago. No crees un segundo cobro.");
            return new MpPrepared(link,null,false);
        }
        var rows=jdbc.query("""
            SELECT b.organization_id,o.total_pen,o.reservation_expires_at_utc
            FROM supplement_orders o JOIN accounts a ON a.id=o.account_id JOIN branches b ON b.id=o.branch_id
            WHERE o.id=? AND lower(a.email)=lower(?) AND a.status='ACTIVO' AND b.status='ACTIVO'
              AND o.order_status='PENDIENTE_PAGO' AND o.payment_status='PENDIENTE'
              AND o.payment_method='TARJETA_PASARELA' AND o.stock_reserved AND NOT o.stock_released
              AND NOT o.financial_review_required FOR UPDATE OF o
            """,(r,n)->new MpPrepared(new LinkStatus(UUID.randomUUID(),orderId,r.getBigDecimal(2),"CREATING","",
                    r.getTimestamp(3).toLocalDateTime().toInstant(java.time.ZoneOffset.UTC).minusSeconds(30),MP),r.getObject(1,UUID.class),true),orderId,memberEmail);
        if(rows.size()!=1)throw new ConflictException("El pedido no admite un nuevo checkout de prueba.");
        var prepared=rows.getFirst();var link=prepared.link();
        if(mercadoPago==null || !mercadoPago.configured(prepared.organizationId()))throw new IllegalStateException("Mercado Pago sandbox no está configurado para esta empresa.");
        if(!link.expiresAt().isAfter(clock.instant().plusSeconds(60)))throw new ConflictException("La reserva está por vencer. Revisa el pedido.");
        jdbc.update("""
            INSERT INTO supplement_payment_links(id,order_id,amount_pen,provider_link_id,provider_url,status,expires_at_utc,provider,organization_id)
            VALUES (?,?,?,?,'','CREATING',?,'MERCADOPAGO_SANDBOX',?)
            """,link.id(),orderId,link.amountPen(),"mp_pending_"+link.id(),java.sql.Timestamp.from(link.expiresAt()),prepared.organizationId());
        jdbc.update("UPDATE supplement_orders SET payment_environment='SANDBOX' WHERE id=?",orderId);
        return prepared;
    }

    private LinkStatus sendMercadoPago(MpPrepared prepared,String memberEmail) {
        if(prepared==null)throw new IllegalStateException("No se pudo registrar el intento de pago.");
        if(!prepared.create())return prepared.link();
        var link=prepared.link();
        try {
            var checkout=mercadoPago.createCheckout(prepared.organizationId(),link.id(),link.amountPen(),link.expiresAt());
            transactions.executeWithoutResult(ignored->jdbc.update("""
                UPDATE supplement_payment_links SET provider_link_id=?,provider_url=?,
                  status=CASE WHEN status='CREATING' THEN 'PENDING' ELSE status END,updated_at_utc=CURRENT_TIMESTAMP
                WHERE id=? AND provider='MERCADOPAGO_SANDBOX'
                """,checkout.id(),checkout.url(),link.id()));
        }catch(RuntimeException unknown){
            transactions.executeWithoutResult(ignored->jdbc.update("UPDATE supplement_payment_links SET status='UNKNOWN',updated_at_utc=CURRENT_TIMESTAMP WHERE id=? AND status='CREATING'",link.id()));
        }
        return status(link.id(),memberEmail);
    }

    /** Authenticate before any provider HTTP/SQL. A signed callback still needs a server-side payment lookup. */
    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    public void processMercadoPagoEvent(UUID organizationId,String paymentId,String requestId,String signature,JsonNode notification) {
        if(mercadoPago==null || !mercadoPago.validWebhook(organizationId,paymentId,requestId,signature,clock.instant()))
            throw new AccessDeniedException("La notificación de pago no tiene una firma válida.");
        if(notification==null || !"order".equals(notification.path("type").asText())
                || !notification.path("live_mode").isBoolean() || notification.path("live_mode").asBoolean()
                || !paymentId.equals(notification.path("data").path("id").asText()))throw new IllegalArgumentException("Notificación de pago inválida.");
        var payment=mercadoPago.lookupCheckoutPayment(organizationId,paymentId);
        transactions.executeWithoutResult(ignored->finalizeMercadoPago(organizationId,payment));
    }

    private boolean mercadoPagoOrderCanAccept(Pending link) {
        var states=jdbc.query("""
            SELECT order_status,payment_status,payment_method,total_pen,stock_released,reservation_expires_at_utc,
              financial_review_required FROM supplement_orders WHERE id=? FOR UPDATE
            """,(r,n)->!r.getBoolean("financial_review_required") && "PENDIENTE_PAGO".equals(r.getString(1))
                && "PENDIENTE".equals(r.getString(2)) && "TARJETA_PASARELA".equals(r.getString(3))
                && r.getBigDecimal(4).compareTo(link.amountPen())==0 && !r.getBoolean(5)
                && r.getTimestamp(6)!=null && r.getTimestamp(6).toLocalDateTime().toInstant(java.time.ZoneOffset.UTC).isAfter(clock.instant()),link.orderId());
        return states.size()==1 && states.getFirst();
    }

    private void finalizeMercadoPago(UUID organization,PaymentGatewayProvider.HostedPayment payment) {
        var links=jdbc.query("""
            SELECT l.id,l.order_id,l.amount_pen,l.status,l.expires_at_utc
            FROM supplement_payment_links l JOIN supplement_orders o ON o.id=l.order_id JOIN branches b ON b.id=o.branch_id
            WHERE l.id=? AND l.provider='MERCADOPAGO_SANDBOX' AND l.organization_id=? AND b.organization_id=? FOR UPDATE OF l
            """,(r,n)->new Pending(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getBigDecimal(3),r.getString(4),r.getTimestamp(5).toInstant()),payment.operationId(),organization,organization);
        if(links.size()!=1)return;
        Pending link=links.getFirst();UUID event=UUID.randomUUID();
        int claimed=jdbc.update("""
            INSERT INTO supplement_gateway_events(id,organization_id,order_id,provider,provider_payment_id,payment_status,amount_pen,refunded_amount_pen,result)
            VALUES (?,?,?,'MERCADOPAGO_SANDBOX',?,?,?,?,'PROCESSING') ON CONFLICT DO NOTHING
            """,event,organization,link.orderId(),payment.id(),payment.status(),payment.amountPen(),payment.refundedAmountPen());
        if(claimed==0)return;
        String result="IGNORED";
        if("canceled".equals(payment.status())) {
            jdbc.update("UPDATE supplement_payment_links SET status='EXPIRED',updated_at_utc=CURRENT_TIMESTAMP WHERE id=?",link.id());
            var owners=jdbc.query("""
                SELECT a.email FROM supplement_orders o JOIN accounts a ON a.id=o.account_id
                WHERE o.id=? AND o.payment_environment='SANDBOX' AND o.order_status='PENDIENTE_PAGO' AND o.payment_status='PENDIENTE'
                """,(r,n)->r.getString(1),link.orderId());
            if(owners.size()==1)orders.cancelOrder(owners.getFirst(),link.orderId(),"Cancelacion Orders sandbox verificada");
            result="APPLIED";
            jdbc.update("UPDATE supplement_gateway_commands SET status='CONFIRMED',updated_at_utc=CURRENT_TIMESTAMP WHERE order_id=? AND kind='CANCEL'",link.orderId());
        }else if(payment.refundedAmountPen().signum()>0 || java.util.Set.of("refunded","charged_back","in_mediation").contains(payment.status())) {
            orders.holdProviderPaymentForReview(link.orderId(),payment.id(),"MERCADOPAGO_SANDBOX",payment.status());
            jdbc.update("UPDATE supplement_payment_links SET status='REVIEW',updated_at_utc=CURRENT_TIMESTAMP WHERE id=?",link.id());result="REVIEW";
            if("refunded".equals(payment.status()))jdbc.update("UPDATE supplement_gateway_commands SET status='CONFIRMED',updated_at_utc=CURRENT_TIMESTAMP WHERE order_id=? AND kind='REFUND'",link.orderId());
        }else if("approved".equals(payment.status())) {
            if(payment.amountPen().compareTo(link.amountPen())!=0 || !"PEN".equals(payment.currency())) {
                jdbc.update("UPDATE supplement_payment_links SET status='REVIEW',updated_at_utc=CURRENT_TIMESTAMP WHERE id=?",link.id());result="REVIEW";
            }else if("PAID".equals(link.status())) {
                String accepted=jdbc.queryForObject("SELECT provider_transaction_id FROM supplement_payment_links WHERE id=?",String.class,link.id());
                if(!("mp_test_"+payment.id()).equals(accepted)) {orders.holdProviderPaymentForReview(link.orderId(),payment.id(),MP,"multiple_payments");result="REVIEW";}
            }else if(!java.util.Set.of("CREATING","PENDING","UNKNOWN").contains(link.status()) || !link.expiresAt().isAfter(clock.instant())) {
                jdbc.update("UPDATE supplement_payment_links SET status='REVIEW',updated_at_utc=CURRENT_TIMESTAMP WHERE id=?",link.id());result="REVIEW";
            }else if(!mercadoPagoOrderCanAccept(link)) {
                jdbc.update("UPDATE supplement_payment_links SET status='REVIEW',updated_at_utc=CURRENT_TIMESTAMP WHERE id=?",link.id());result="REVIEW";
            }else {
                orders.confirmProviderPayment(link.orderId(),link.amountPen(),"mp_test_"+payment.id(),MP);
                jdbc.update("""
                    UPDATE supplement_payment_links SET status='PAID',provider_transaction_id=?,gateway_fee_pen=?,merchant_net_pen=?,
                      financial_snapshot_status=?,updated_at_utc=CURRENT_TIMESTAMP WHERE id=?
                    ""","mp_test_"+payment.id(),payment.gatewayFeePen(),payment.merchantNetPen(),
                    payment.gatewayFeePen()!=null&&payment.merchantNetPen()!=null?"PROVIDER_REPORTED":"PENDING_RECONCILIATION",link.id());result="APPLIED";
            }
        }
        jdbc.update("UPDATE supplement_gateway_events SET result=? WHERE id=?",result,event);
    }

    /** Called only after controller ownership or OrderScopeGuard authorization. No HTTP is run under the local lock. */
    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    public SandboxAction sandboxAction(UUID orderId,UUID requestId,String kind,String actor,String reason) {
        if(requestId==null || !java.util.Set.of("CANCEL","REFUND").contains(kind) || reason==null || reason.isBlank() || reason.length()>500)
            throw new IllegalArgumentException("Identificador y motivo son obligatorios.");
        Command command=transactions.execute(ignored->prepareSandboxAction(orderId,requestId,kind,actor,reason));
        if(command==null)throw new IllegalStateException("No se pudo registrar la operacion.");
        if(!command.created())return command.state();
        try {
            // GET proves current seller, amount, environment and external reference before the provider mutation.
            var before=mercadoPago.lookupCheckoutPayment(command.organization(),command.providerId());
            UUID expected=jdbc.queryForObject("SELECT id FROM supplement_payment_links WHERE order_id=?",UUID.class,orderId);
            if(!before.operationId().equals(expected))throw new ConflictException("La referencia de Orders requiere revision.");
            if("CANCEL".equals(kind)) {
                if(!java.util.Set.of("created","action_required").contains(before.status()))throw new ConflictException("La order ya no admite cancelacion.");
                mercadoPago.cancelCheckout(command.organization(),command.providerId(),command.state().id());
            }else {
                if(!"approved".equals(before.status()) || before.refundedAmountPen().signum()!=0)throw new ConflictException("La order requiere revision antes del reembolso total.");
                mercadoPago.refundCheckout(command.organization(),command.providerId(),command.state().id());
            }
            reconcileSandbox(orderId);
        }catch(RuntimeException uncertain) {
            transactions.executeWithoutResult(ignored->jdbc.update("UPDATE supplement_gateway_commands SET status='UNKNOWN',updated_at_utc=CURRENT_TIMESTAMP WHERE id=? AND status='REQUESTED'",command.state().id()));
        }
        return actionState(command.state().id());
    }

    private Command prepareSandboxAction(UUID orderId,UUID requestId,String kind,String actor,String reason) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",rs->{},orderId.toString());
        var existing=jdbc.query("SELECT id,kind,status FROM supplement_gateway_commands WHERE order_id=? AND kind=?",
                (r,n)->new SandboxAction(r.getObject(1,UUID.class),r.getString(2),r.getString(3),"SANDBOX"),orderId,kind);
        if(!existing.isEmpty())return new Command(existing.getFirst(),null,orderId,null,false);
        var links=jdbc.query("""
            SELECT l.organization_id,l.provider_link_id,o.payment_status,o.total_pen
            FROM supplement_payment_links l JOIN supplement_orders o ON o.id=l.order_id
            WHERE l.order_id=? AND l.provider='MERCADOPAGO_SANDBOX' AND o.payment_environment='SANDBOX'
              AND NOT o.financial_review_required FOR UPDATE OF o,l
            """,(r,n)->new Object[]{r.getObject(1,UUID.class),r.getString(2),r.getString(3)},orderId);
        if(links.size()!=1)throw new ConflictException("No existe una order sandbox apta para esta operacion.");
        var link=links.getFirst();UUID organization=(UUID)link[0];String providerId=(String)link[1];
        if(!com.gymvip.integration.MercadoPagoSandboxPolicy.testOrderId(providerId) || mercadoPago==null || !mercadoPago.configured(organization))
            throw new ConflictException("El proveedor sandbox requiere configuracion y conciliacion.");
        if(("REFUND".equals(kind) && !"VERIFICADO".equals(link[2])) || ("CANCEL".equals(kind) && !"PENDIENTE".equals(link[2])))
            throw new ConflictException("El estado del pago no admite esta operacion.");
        jdbc.update("INSERT INTO supplement_gateway_commands(id,organization_id,order_id,kind,status,actor,reason) VALUES (?,?,?,?,'REQUESTED',?,?)",
                requestId,organization,orderId,kind,actor,reason.trim());
        orders.holdProviderPaymentForReview(orderId,providerId,MP,kind.toLowerCase(java.util.Locale.ROOT)+"_requested");
        return new Command(new SandboxAction(requestId,kind,"REQUESTED","SANDBOX"),organization,orderId,providerId,true);
    }

    private SandboxAction actionState(UUID commandId) {
        return jdbc.query("SELECT id,kind,status FROM supplement_gateway_commands WHERE id=?",(r,n)->
                new SandboxAction(r.getObject(1,UUID.class),r.getString(2),r.getString(3),"SANDBOX"),commandId).stream()
                .findFirst().orElseThrow(()->new ResourceNotFoundException("Operacion no encontrada."));
    }

    /** Explicit repair/read endpoint, not automatic polling. Caller must authorize the order scope first. */
    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    public LinkStatus reconcileSandbox(UUID orderId) {
        var links=jdbc.query("SELECT id,organization_id,provider_link_id FROM supplement_payment_links WHERE order_id=? AND provider='MERCADOPAGO_SANDBOX'",
                (r,n)->new Object[]{r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getString(3)},orderId);
        if(links.size()!=1)throw new ResourceNotFoundException("Order sandbox no encontrada.");
        var link=links.getFirst();UUID organization=(UUID)link[1];
        var proof=mercadoPago.lookupCheckoutPayment(organization,(String)link[2]);
        if(!proof.operationId().equals(link[0]))throw new ConflictException("La referencia externa de Orders requiere revision.");
        transactions.executeWithoutResult(ignored->finalizeMercadoPago(organization,proof));
        return readStatus((UUID)link[0]);
    }
}
