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
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.*;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MercadoPagoCancellationHoldTest {
    private static final UUID ORG=UUID.randomUUID(), LINK=UUID.randomUUID(), ORDER=UUID.randomUUID();
    private static final String REMOTE="ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9";
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final SupplementOrderService orders=mock(SupplementOrderService.class);
    private final MercadoPagoSandboxClient provider=mock(MercadoPagoSandboxClient.class);
    private final TransactionTemplate tx=mock(TransactionTemplate.class);
    private final ObjectMapper json=new ObjectMapper();
    private final SupplementPaymentLinkService service=new SupplementPaymentLinkService(jdbc,orders,
            mock(CulqiClient.class),json,Clock.systemUTC(),tx,provider);

    private void observe(BigDecimal refunded,int claimed) throws Exception {
        when(provider.validWebhook(eq(ORG),eq(REMOTE),anyString(),anyString(),any())).thenReturn(true);
        when(provider.lookupCheckoutPayment(ORG,REMOTE)).thenReturn(new HostedPayment(REMOTE,LINK,
                new BigDecimal("14.00"),"PEN","canceled",refunded,null,null));
        doAnswer(call->{((Consumer<TransactionStatus>)call.getArgument(0)).accept(mock(TransactionStatus.class));return null;})
                .when(tx).executeWithoutResult(any());
        ResultSet row=mock(ResultSet.class);
        when(row.getObject(1,UUID.class)).thenReturn(LINK);
        when(row.getObject(2,UUID.class)).thenReturn(ORDER);
        when(row.getBigDecimal(3)).thenReturn(new BigDecimal("14.00"));
        when(row.getString(4)).thenReturn("PENDING");
        when(row.getTimestamp(5)).thenReturn(Timestamp.from(Instant.now().plusSeconds(600)));
        when(row.getString(6)).thenReturn(REMOTE);
        when(jdbc.query(contains("FOR UPDATE OF l"),any(RowMapper.class),eq(LINK),eq(ORG),eq(ORG)))
                .thenAnswer(call->List.of(((RowMapper<?>)call.getArgument(1)).mapRow(row,0)));
        when(jdbc.query(contains("SELECT a.email"),any(RowMapper.class),eq(ORDER))).thenReturn(List.of("member@example.test"));
        when(jdbc.update(contains("INSERT INTO supplement_gateway_events"),any(UUID.class),eq(ORG),eq(ORDER),
                eq(REMOTE),anyString(),any(BigDecimal.class),any(BigDecimal.class))).thenReturn(claimed);
        service.processMercadoPagoEvent(ORG,REMOTE,"synthetic-request","synthetic-signature",
                json.readTree("{\"type\":\"order\",\"live_mode\":false,\"data\":{\"id\":\""+REMOTE+"\"}}"));
    }

    @Test void canceledWithARefundCannotCancelTheLocalOrderOrResolveItsHold() throws Exception {
        observe(BigDecimal.ONE,1);
        verify(orders,never()).cancelOrder(anyString(),any(),anyString());
        verify(orders,never()).cancelConfirmedSandboxOrder(any(),any(),anyString());
        verify(orders).holdProviderPaymentForReview(ORDER,REMOTE,"MERCADOPAGO_SANDBOX","canceled",BigDecimal.ONE);
        verify(orders,never()).releaseConfirmedSandboxCancellationHold(any(),anyString());
    }

    @Test void duplicateCanceledObservationWithARefundStillHoldsTheOrderForReview() throws Exception {
        observe(BigDecimal.ONE,0);
        verify(orders,never()).cancelOrder(anyString(),any(),anyString());
        verify(orders,never()).cancelConfirmedSandboxOrder(any(),any(),anyString());
        verify(orders).holdProviderPaymentForReview(ORDER,REMOTE,"MERCADOPAGO_SANDBOX","canceled");
        verify(jdbc).update(contains("UPDATE supplement_payment_links SET status='REVIEW'"),eq(LINK));
        verify(orders,never()).releaseConfirmedSandboxCancellationHold(any(),anyString());
    }

    @Test void confirmedCancellationAndDuplicateBothAttemptOnlyTheGuardedHoldResolution() throws Exception {
        observe(BigDecimal.ZERO,1);
        verify(orders).cancelConfirmedSandboxOrder(eq(ORDER),any(UUID.class),eq(REMOTE));
        verify(orders).releaseConfirmedSandboxCancellationHold(ORDER,REMOTE);
        clearInvocations(orders);
        observe(BigDecimal.ZERO,0);
        verify(orders,never()).cancelOrder(anyString(),any(),anyString());
        verify(orders,never()).cancelConfirmedSandboxOrder(any(),any(),anyString());
        verify(orders).releaseConfirmedSandboxCancellationHold(ORDER,REMOTE);
    }
}
