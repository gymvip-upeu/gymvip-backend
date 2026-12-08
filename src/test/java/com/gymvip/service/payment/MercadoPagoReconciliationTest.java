package com.gymvip.service.payment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.integration.CulqiClient;
import com.gymvip.integration.MercadoPagoSandboxClient;
import com.gymvip.integration.PaymentGatewayProvider.HostedPayment;
import com.gymvip.service.SupplementOrderService;
import com.gymvip.service.SupplementPaymentLinkService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MercadoPagoReconciliationTest {
    private static final UUID ORG=UUID.randomUUID(),LINK=UUID.randomUUID(),ORDER=UUID.randomUUID();
    private static final Instant NOW=Instant.parse("2026-12-02T12:00:00Z");
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final SupplementOrderService orders=mock(SupplementOrderService.class);
    private final MercadoPagoSandboxClient provider=mock(MercadoPagoSandboxClient.class);
    private final TransactionTemplate tx=mock(TransactionTemplate.class);
    private final ObjectMapper json=new ObjectMapper();
    private final SupplementPaymentLinkService service=new SupplementPaymentLinkService(jdbc,orders,
            mock(CulqiClient.class),json,Clock.fixed(NOW,ZoneOffset.UTC),tx,provider);

    private void authenticated(HostedPayment payment) {
        when(provider.validWebhook(ORG,"ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9","request-qa","signature",NOW)).thenReturn(true);
        when(provider.lookupCheckoutPayment(ORG,"ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9")).thenReturn(payment);
        doAnswer(call->{((Consumer<TransactionStatus>)call.getArgument(0)).accept(mock(TransactionStatus.class));return null;})
            .when(tx).executeWithoutResult(any());
    }
    private HostedPayment payment(String status,BigDecimal amount) {
        return new HostedPayment("ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9",LINK,amount,"PEN",status,BigDecimal.ZERO,null,null);
    }
    private void link(String status) throws Exception { link(status,"mp_pending_"+LINK); }
    private void link(String status,String remote) throws Exception {
        ResultSet row=mock(ResultSet.class);
        when(row.getObject(1,UUID.class)).thenReturn(LINK);
        when(row.getObject(2,UUID.class)).thenReturn(ORDER);
        when(row.getBigDecimal(3)).thenReturn(new BigDecimal("120.00"));
        when(row.getString(4)).thenReturn(status);
        when(row.getTimestamp(5)).thenReturn(Timestamp.from(NOW.plusSeconds(600)));
        when(row.getString(6)).thenReturn(remote);
        when(jdbc.query(contains("FOR UPDATE OF l"),any(RowMapper.class),eq(LINK),eq(ORG),eq(ORG)))
            .thenAnswer(call->List.of(((RowMapper<?>)call.getArgument(1)).mapRow(row,0)));
    }
    private void claim(int count) {
        when(jdbc.update(contains("INSERT INTO supplement_gateway_events"),any(UUID.class),eq(ORG),eq(ORDER),
                eq("ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9"),anyString(),any(BigDecimal.class),any(BigDecimal.class))).thenReturn(count);
    }
    private void notifyPayment() throws Exception {
        service.processMercadoPagoEvent(ORG,"ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9","request-qa","signature",
                json.readTree("{\"type\":\"order\",\"live_mode\":false,\"data\":{\"id\":\"ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9\"}}"));
    }
    @Test void invalidSignatureCannotContactProviderOrDatabase() {
        assertThrows(AccessDeniedException.class,()->service.processMercadoPagoEvent(ORG,"ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9","request-qa","invalid",json.createObjectNode()));
        verify(provider,never()).lookupCheckoutPayment(any(),anyString());
        verifyNoInteractions(jdbc,orders,tx);
    }
    @Test void signatureDoesNotAuthorizeDifferentBodyPayment() {
        when(provider.validWebhook(ORG,"ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9","request-qa","signature",NOW)).thenReturn(true);
        assertThrows(IllegalArgumentException.class,()->service.processMercadoPagoEvent(ORG,"ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9","request-qa","signature",
                json.readTree("{\"type\":\"order\",\"live_mode\":false,\"data\":{\"id\":\"ORDTST00000000000000000000000000\"}}")));
        verify(provider,never()).lookupCheckoutPayment(any(),anyString());verifyNoInteractions(jdbc,orders,tx);
    }
    @Test void providerProofCannotApproveAnAmountDifferentFromServerOrder() throws Exception {
        authenticated(payment("approved",new BigDecimal("1.00")));link("PENDING");claim(1);notifyPayment();
        verify(orders).holdProviderPaymentForReview(ORDER,"ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9","MERCADOPAGO_SANDBOX","identity_or_amount_mismatch");
        verify(jdbc).update(contains("SET status='REVIEW'"),eq(LINK));
        verify(jdbc).update(contains("UPDATE supplement_gateway_events SET result"),eq("REVIEW"),any(UUID.class));
    }
    @Test void signedPaymentForAnotherOrganizationCannotMutateAnyOrder() throws Exception {
        authenticated(payment("approved",new BigDecimal("120.00")));notifyPayment();
        verifyNoInteractions(orders);verify(jdbc,never()).update(anyString(),any(Object[].class));
    }
    @Test void duplicateProviderObservationDoesNotRepeatConfirmation() throws Exception {
        authenticated(payment("approved",new BigDecimal("120.00")));link("PENDING");claim(0);notifyPayment();
        verifyNoInteractions(orders);
        verify(jdbc,never()).update(contains("UPDATE supplement_gateway_events SET result"),anyString(),any(UUID.class));
    }
    @Test void disputedPaymentPlacesDeliveryOnHoldWithoutRestoringStock() throws Exception {
        authenticated(payment("in_mediation",new BigDecimal("120.00")));link("PAID");claim(1);notifyPayment();
        verify(orders).holdProviderPaymentForReview(ORDER,"ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9","MERCADOPAGO_SANDBOX","in_mediation",BigDecimal.ZERO);
        verify(orders,never()).confirmProviderPayment(any(),any(),anyString(),anyString());
    }

    @Test void signedObservationRecoversRemoteIdentityAfterCreationResponseWasLost() throws Exception {
        authenticated(payment("created",new BigDecimal("120.00")));link("UNKNOWN");claim(1);notifyPayment();
        verify(jdbc).update(contains("SET provider_link_id=?"),eq("ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9"),nullable(String.class),eq(LINK));
        verify(orders,never()).confirmProviderPayment(any(),any(),anyString(),anyString());
    }

    @Test void anotherRemoteOrderNeverReplacesAnExistingBinding() throws Exception {
        authenticated(payment("approved",new BigDecimal("120.00")));link("PAID","ORDTSTOTHER");claim(1);notifyPayment();
        verify(jdbc,never()).update(contains("SET provider_link_id=?"),anyString(),nullable(String.class),any(UUID.class));
        verify(orders).holdProviderPaymentForReview(ORDER,"ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9","MERCADOPAGO_SANDBOX","identity_or_amount_mismatch");
        verify(orders,never()).confirmProviderPayment(any(),any(),anyString(),anyString());
    }

    @Test void trustedGetRestoresUrlWithoutApprovingPayment() throws Exception {
        String url="https://www.mercadopago.com.pe/checkout/v1/redirect?order_id=ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9";
        authenticated(new HostedPayment("ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9",LINK,new BigDecimal("120.00"),"PEN","created",BigDecimal.ZERO,null,null,url));
        link("UNKNOWN");claim(1);notifyPayment();
        verify(jdbc).update(contains("SET provider_link_id=?"),eq("ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9"),eq(url),eq(LINK));
        verify(jdbc).update(contains("status IN ('CREATING','UNKNOWN')"),eq(LINK));
        verify(orders,never()).confirmProviderPayment(any(),any(),anyString(),anyString());
    }

    @Test void cancellationCannotRewriteAlreadyPaidLocalOrder() throws Exception {
        authenticated(payment("canceled",new BigDecimal("120.00")));link("PAID");claim(1);notifyPayment();
        verify(orders,never()).cancelOrder(anyString(),any(),anyString());
        verify(orders,never()).cancelConfirmedSandboxOrder(any(),any(),anyString());
        verify(jdbc,never()).update(contains("SET status='EXPIRED'"),eq(LINK));
        verify(orders).holdProviderPaymentForReview(ORDER,"ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9","MERCADOPAGO_SANDBOX","canceled_state_mismatch");
    }

    private void reconcileCandidate(String remote) throws Exception {
        ResultSet row=mock(ResultSet.class);
        when(row.getObject(1,UUID.class)).thenReturn(LINK);when(row.getObject(2,UUID.class)).thenReturn(ORG);
        when(row.getString(3)).thenReturn(remote);
        when(jdbc.query(startsWith("SELECT id,organization_id,provider_link_id"),any(RowMapper.class),eq(ORDER)))
                .thenAnswer(call->List.of(((RowMapper<?>)call.getArgument(1)).mapRow(row,0)));
    }

    @Test void operatorReferenceIsRecoveredOnlyThroughTrustedProviderGet() throws Exception {
        String remote="ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9";
        authenticated(payment("created",new BigDecimal("120.00")));link("UNKNOWN");claim(1);
        reconcileCandidate("mp_pending_"+LINK);
        ResultSet row=mock(ResultSet.class);
        when(row.getObject(1,UUID.class)).thenReturn(LINK);when(row.getObject(2,UUID.class)).thenReturn(ORDER);
        when(row.getBigDecimal(3)).thenReturn(new BigDecimal("120.00"));when(row.getString(4)).thenReturn("UNKNOWN");
        when(row.getTimestamp(6)).thenReturn(Timestamp.from(NOW.plusSeconds(600)));when(row.getString(7)).thenReturn("MERCADOPAGO_SANDBOX");
        when(jdbc.query(contains("SELECT id,order_id,amount_pen,status,provider_url"),any(RowMapper.class),eq(LINK)))
                .thenAnswer(call->List.of(((RowMapper<?>)call.getArgument(1)).mapRow(row,0)));
        service.reconcileSandbox(ORDER,remote,"operator@example.test");
        verify(provider).lookupCheckoutPayment(ORG,remote);
        verify(jdbc).update(contains("SET provider_link_id=?"),eq(remote),nullable(String.class),eq(LINK));
        verify(orders,never()).confirmProviderPayment(any(),any(),anyString(),anyString());
    }

    @Test void operatorCannotReplaceBoundOrderOrUseAnotherExternalReference() throws Exception {
        String remote="ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9";
        reconcileCandidate("ORDTSTOTHER");
        assertThrows(com.gymvip.exception.ConflictException.class,()->service.reconcileSandbox(ORDER,remote,"operator@example.test"));
        verify(provider,never()).lookupCheckoutPayment(any(),anyString());
        reconcileCandidate("mp_pending_"+LINK);
        when(provider.lookupCheckoutPayment(ORG,remote)).thenReturn(new HostedPayment(remote,UUID.randomUUID(),new BigDecimal("120.00"),"PEN","created",BigDecimal.ZERO,null,null));
        assertThrows(com.gymvip.exception.ConflictException.class,()->service.reconcileSandbox(ORDER,remote,"operator@example.test"));
        verify(jdbc,never()).update(contains("SET provider_link_id=?"),anyString(),nullable(String.class),any(UUID.class));
    }
}
