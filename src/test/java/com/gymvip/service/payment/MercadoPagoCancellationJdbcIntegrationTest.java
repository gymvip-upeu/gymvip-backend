package com.gymvip.service.payment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.dto.RegisterClientRequest;
import com.gymvip.dto.SupplementOrderDtos.CheckoutRequest;
import com.gymvip.dto.SupplementOrderDtos.UpdateCartItemRequest;
import com.gymvip.integration.CulqiClient;
import com.gymvip.integration.MercadoPagoSandboxClient;
import com.gymvip.integration.PaymentGatewayProvider.HostedPayment;
import com.gymvip.service.MemberWorkspaceService;
import com.gymvip.service.SupplementOrderService;
import com.gymvip.service.SupplementPaymentLinkService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import java.math.BigDecimal;
import java.time.*;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real PostgreSQL and both real services; provider HTTP is mocked. Uses the existing CI database. */
@org.springframework.context.annotation.Import(com.gymvip.support.IsolatedPostgresTestConfiguration.class)
@org.springframework.test.context.TestPropertySource(properties={"spring.config.import=","app.seed.dev-defaults-enabled=false"})
@SpringBootTest
@Transactional
class MercadoPagoCancellationJdbcIntegrationTest {
    @Autowired org.springframework.context.ApplicationContext staffFixtureContext;

    private static final Instant NOW=Instant.parse("2026-12-02T18:00:00Z");
    private static final String REMOTE="ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9", REASON="Cancelacion solicitada de QA";
    @Autowired JdbcTemplate jdbc;
    @Autowired MemberWorkspaceService workspace;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired ObjectMapper json;
    private SupplementOrderService orders;
    private SupplementPaymentLinkService links;
    private MercadoPagoSandboxClient provider;
    private UUID product,order,link,organization,command;
    private String email;

    @BeforeEach void fixture() {
        com.gymvip.support.IsolatedStaffFixtures.ensure(staffFixtureContext);
        var clock=Clock.fixed(NOW,ZoneOffset.UTC);
        orders=new SupplementOrderService(jdbc,workspace,clock);
        provider=mock(MercadoPagoSandboxClient.class);
        links=new SupplementPaymentLinkService(jdbc,orders,mock(CulqiClient.class),json,clock,
                new TransactionTemplate(transactionManager),provider);
        email="cancel-jdbc-"+UUID.randomUUID()+"@example.test";
        workspace.register(new MemberWorkspaceService.Registration(new RegisterClientRequest("Cancelacion","Prueba",
                LocalDate.of(1990,1,1),"PE","DNI",String.valueOf(10000000+new java.security.SecureRandom().nextInt(89999999)),null,email),
                "QA JDBC",true),"admin@vipcenterfit.pe");
        product=UUID.randomUUID();
        jdbc.update("""
            INSERT INTO supplements(id,name,brand,category,presentation,net_content,description,price_pen,availability,published,stock,created_at_utc,updated_at_utc)
            VALUES (?,?,'QA','OTROS','Barra','60 g','Cancelacion JDBC',14.00,'DISPONIBLE',true,5,?,?)
            """,product,"Cancelacion "+product,LocalDateTime.ofInstant(NOW,ZoneOffset.UTC),LocalDateTime.ofInstant(NOW,ZoneOffset.UTC));
        orders.updateCartItem(email,new UpdateCartItemRequest(product,1));
        order=orders.checkout(email,new CheckoutRequest("TRANSFERENCIA_MANUAL",null,"cancel-"+UUID.randomUUID())).id();
        jdbc.update("UPDATE supplement_orders SET payment_method='TARJETA_PASARELA',payment_environment='SANDBOX' WHERE id=?",order);
        organization=jdbc.queryForObject("SELECT b.organization_id FROM supplement_orders o JOIN branches b ON b.id=o.branch_id WHERE o.id=?",UUID.class,order);
        link=UUID.randomUUID();command=UUID.randomUUID();
        jdbc.update("""
            INSERT INTO supplement_payment_links(id,order_id,amount_pen,provider_link_id,provider_url,status,expires_at_utc,provider,organization_id)
            VALUES (?,?,14.00,?,'','PENDING',?,'MERCADOPAGO_SANDBOX',?)
            """,link,order,REMOTE,java.sql.Timestamp.from(NOW.plusSeconds(600)),organization);
        when(provider.configured(organization)).thenReturn(true);
    }

    private HostedPayment payment(String status,BigDecimal refunded) {
        return new HostedPayment(REMOTE,link,new BigDecimal("14.00"),"PEN",status,refunded,null,null);
    }
    private void pendingCancellation() {
        when(provider.lookupCheckoutPayment(organization,REMOTE)).thenReturn(payment("created",BigDecimal.ZERO));
        doThrow(new IllegalStateException("Synthetic timeout")).when(provider).cancelCheckout(organization,REMOTE,command);
        assertEquals("UNKNOWN",links.sandboxAction(order,command,"CANCEL",email,REASON).status());
        assertTrue(review());assertEquals(4,stock());
    }
    private boolean review() { return Boolean.TRUE.equals(jdbc.queryForObject("SELECT financial_review_required FROM supplement_orders WHERE id=?",Boolean.class,order)); }
    private int stock() { return jdbc.queryForObject("SELECT stock FROM supplements WHERE id=?",Integer.class,product); }
    private String state() { return jdbc.queryForObject("SELECT order_status FROM supplement_orders WHERE id=?",String.class,order); }
    private String commandState() { return jdbc.queryForObject("SELECT status FROM supplement_gateway_commands WHERE id=?",String.class,command); }
    private int auditCount(String action) { return jdbc.queryForObject("SELECT count(*) FROM supplement_order_audit WHERE order_id=? AND action=?",Integer.class,order,action); }
    private void canceledProof() {
        when(provider.lookupCheckoutPayment(organization,REMOTE)).thenReturn(payment("canceled",BigDecimal.ZERO));
        links.reconcileSandbox(order);
    }

    @Test void successfulCancelClearsOnlyItsTemporaryHoldAndDuplicateNeverReleasesStockTwice() {
        when(provider.lookupCheckoutPayment(organization,REMOTE)).thenReturn(payment("created",BigDecimal.ZERO),payment("canceled",BigDecimal.ZERO));
        assertEquals("CONFIRMED",links.sandboxAction(order,command,"CANCEL",email,REASON).status());
        assertEquals("CANCELADO",state());assertFalse(review());assertEquals(5,stock());
        assertEquals(1,auditCount("ORDER_CANCELLED"));assertEquals(1,auditCount("GATEWAY_CANCEL_HOLD_RELEASED"));
        canceledProof();
        assertFalse(review());assertEquals(5,stock());
        assertEquals(1,auditCount("ORDER_CANCELLED"));assertEquals(1,auditCount("GATEWAY_CANCEL_HOLD_RELEASED"));
    }

    @Test void sameCommandRecoversFromTimeoutOnlyAfterAuthoritativeCanceledGet() {
        pendingCancellation();
        when(provider.lookupCheckoutPayment(organization,REMOTE)).thenReturn(payment("canceled",BigDecimal.ZERO));
        assertEquals("CONFIRMED",links.sandboxAction(order,command,"CANCEL",email,REASON).status());
        assertEquals("CANCELADO",state());assertFalse(review());assertEquals(5,stock());
        verify(provider,times(1)).cancelCheckout(organization,REMOTE,command);
    }

    private void legacyCanceledObservation(BigDecimal refunded) {
        pendingCancellation();
        jdbc.update("UPDATE supplement_payment_links SET status='EXPIRED' WHERE id=?",link);
        // Reconstruct a legacy cancellation predating the financial-review guard, not a user bypass.
        jdbc.update("UPDATE supplement_orders SET financial_review_required=false WHERE id=?",order);
        orders.cancelOrder(email,order,REASON);
        jdbc.update("UPDATE supplement_orders SET financial_review_required=true WHERE id=?",order);
        jdbc.update("UPDATE supplement_gateway_commands SET status='CONFIRMED' WHERE id=?",command);
        jdbc.update("""
            INSERT INTO supplement_gateway_events(organization_id,order_id,provider,provider_payment_id,payment_status,amount_pen,refunded_amount_pen,result)
            VALUES (?,?,'MERCADOPAGO_SANDBOX',?,'canceled',14,?,'APPLIED')
            """,organization,order,REMOTE,refunded);
    }

    @Test void duplicateTerminalProofCanRepairLegacyTemporaryHoldWithoutRecanceling() {
        legacyCanceledObservation(BigDecimal.ZERO);
        canceledProof();
        assertEquals("CANCELADO",state());assertFalse(review());assertEquals(5,stock());
        assertEquals(1,auditCount("ORDER_CANCELLED"));assertEquals(1,auditCount("GATEWAY_CANCEL_HOLD_RELEASED"));
    }

    @Test void legacyDuplicateCanceledWithPositiveRefundRestoresReviewWithoutReleasingStockAgain() {
        legacyCanceledObservation(BigDecimal.ONE);
        when(provider.lookupCheckoutPayment(organization,REMOTE)).thenReturn(payment("canceled",BigDecimal.ONE));
        links.reconcileSandbox(order);
        assertEquals("CANCELADO",state());assertTrue(review());assertEquals(5,stock());
        assertEquals(1,auditCount("ORDER_CANCELLED"));assertEquals(0,auditCount("GATEWAY_CANCEL_HOLD_RELEASED"));
        assertEquals("REVIEW",jdbc.queryForObject("SELECT status FROM supplement_payment_links WHERE id=?",String.class,link));
        assertEquals("REVIEW",jdbc.queryForObject("SELECT result FROM supplement_gateway_events WHERE order_id=? AND payment_status='canceled'",String.class,order));
    }

    @ParameterizedTest @ValueSource(strings={"independent_audit","review_event","missing_provenance","current_review_command"})
    void independentObservationOrMissingProvenanceNeverLosesItsHold(String observation) {
        pendingCancellation();
        if("independent_audit".equals(observation))orders.holdProviderPaymentForReview(order,REMOTE,"MERCADOPAGO_SANDBOX","in_mediation");
        if("review_event".equals(observation))jdbc.update("""
            INSERT INTO supplement_gateway_events(organization_id,order_id,provider,provider_payment_id,payment_status,amount_pen,refunded_amount_pen,result)
            VALUES (?,?,'MERCADOPAGO_SANDBOX',?,'in_mediation',14,0,'REVIEW')
            """,organization,order,REMOTE);
        if("missing_provenance".equals(observation))jdbc.update("DELETE FROM supplement_order_audit WHERE order_id=? AND action='GATEWAY_PAYMENT_REVIEW'",order);
        if("current_review_command".equals(observation))jdbc.update("UPDATE supplement_gateway_commands SET status='REVIEW' WHERE id=?",command);
        canceledProof();
        assertTrue(review());assertEquals(0,auditCount("GATEWAY_CANCEL_HOLD_RELEASED"));
        if("current_review_command".equals(observation))assertEquals("REVIEW",commandState());
    }

    @ParameterizedTest @ValueSource(strings={"REQUESTED","UNKNOWN","REVIEW"})
    void anotherUnresolvedCommandKeepsItsHold(String status) {
        pendingCancellation();
        jdbc.update("INSERT INTO supplement_gateway_commands(id,organization_id,order_id,kind,status,actor,reason) VALUES (?,?,?,'REFUND',?,?,?)",
                UUID.randomUUID(),organization,order,status,email,"Independent synthetic command");
        canceledProof();assertTrue(review());assertEquals(0,auditCount("GATEWAY_CANCEL_HOLD_RELEASED"));
    }

    @Test void canceledWithPositiveRefundNeverCancelsOrderReleasesStockOrClearsHold() {
        pendingCancellation();
        when(provider.lookupCheckoutPayment(organization,REMOTE)).thenReturn(payment("canceled",BigDecimal.ONE));
        links.reconcileSandbox(order);
        assertEquals("PENDIENTE_PAGO",state());assertTrue(review());assertEquals(4,stock());
        assertEquals(0,auditCount("ORDER_CANCELLED"));assertEquals(0,auditCount("GATEWAY_CANCEL_HOLD_RELEASED"));
        assertEquals("REVIEW",jdbc.queryForObject("SELECT status FROM supplement_payment_links WHERE id=?",String.class,link));
    }

    @Test void aPaidLocalOrderCannotBeCanceledOrHaveItsHoldCleared() {
        pendingCancellation();
        jdbc.update("UPDATE supplement_orders SET payment_status='VERIFICADO',order_status='CONFIRMADO_PREPARACION' WHERE id=?",order);
        canceledProof();assertEquals("CONFIRMADO_PREPARACION",state());assertTrue(review());assertEquals(4,stock());
        assertEquals(0,auditCount("ORDER_CANCELLED"));assertEquals(0,auditCount("GATEWAY_CANCEL_HOLD_RELEASED"));
    }

    @Test void wrongCurrencyCannotResolveTheCancellationHold() {
        pendingCancellation();
        when(provider.lookupCheckoutPayment(organization,REMOTE)).thenReturn(new HostedPayment(REMOTE,link,new BigDecimal("14.00"),"USD","canceled",BigDecimal.ZERO,null,null));
        links.reconcileSandbox(order);
        assertEquals("PENDIENTE_PAGO",state());assertTrue(review());assertEquals(4,stock());
        assertEquals(0,auditCount("GATEWAY_CANCEL_HOLD_RELEASED"));
    }

    @Test void aMemberCannotBypassAReviewHoldOrInventAProviderCancellationProof() {
        pendingCancellation();
        jdbc.update("UPDATE supplement_payment_links SET status='EXPIRED' WHERE id=?",link);
        var conflict=assertThrows(com.gymvip.exception.ConflictException.class,()->orders.cancelOrder(email,order,REASON));
        assertTrue(conflict.getMessage().contains("en revisión"));
        assertThrows(com.gymvip.exception.ConflictException.class,
                ()->orders.cancelConfirmedSandboxOrder(order,UUID.randomUUID(),REMOTE));
        assertEquals("PENDIENTE_PAGO",state());assertTrue(review());assertEquals(4,stock());
        assertEquals(0,auditCount("ORDER_CANCELLED"));
    }
}
