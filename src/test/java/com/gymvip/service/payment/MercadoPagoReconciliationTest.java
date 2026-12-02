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
    private void link(String status) throws Exception {
        ResultSet row=mock(ResultSet.class);
        when(row.getObject(1,UUID.class)).thenReturn(LINK);
        when(row.getObject(2,UUID.class)).thenReturn(ORDER);
        when(row.getBigDecimal(3)).thenReturn(new BigDecimal("120.00"));
        when(row.getString(4)).thenReturn(status);
        when(row.getTimestamp(5)).thenReturn(Timestamp.from(NOW.plusSeconds(600)));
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
        verifyNoInteractions(orders);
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
        verify(orders).holdProviderPaymentForReview(ORDER,"ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9","MERCADOPAGO_SANDBOX","in_mediation");
        verify(orders,never()).confirmProviderPayment(any(),any(),anyString(),anyString());
    }
}
