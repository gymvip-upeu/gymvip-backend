package com.gymvip.service.payment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.exception.ConflictException;
import com.gymvip.integration.CulqiClient;
import com.gymvip.integration.MercadoPagoSandboxClient;
import com.gymvip.integration.PaymentGatewayProvider.HostedPayment;
import com.gymvip.service.SupplementOrderService;
import com.gymvip.service.SupplementPaymentLinkService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MercadoPagoCommandRecoveryTest {
    private static final UUID ORG=UUID.randomUUID(), ORDER=UUID.randomUUID(), LINK=UUID.randomUUID(), COMMAND=UUID.randomUUID();
    private static final String REMOTE="ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9", ACTOR="staff@example.test", REASON="Devolucion total";
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final MercadoPagoSandboxClient provider=mock(MercadoPagoSandboxClient.class);
    private final SupplementOrderService orders=mock(SupplementOrderService.class);
    private final TransactionTemplate tx=mock(TransactionTemplate.class);
    private final ResultSet row=mock(ResultSet.class);
    private final SupplementPaymentLinkService service=new SupplementPaymentLinkService(jdbc,orders,
            mock(CulqiClient.class),new ObjectMapper(),Clock.systemUTC(),tx,provider);

    @BeforeEach void transactionAndExistingUnknownCommand() throws Exception {
        when(tx.execute(any())).thenAnswer(call->((TransactionCallback<?>)call.getArgument(0)).doInTransaction(mock(TransactionStatus.class)));
        doAnswer(call->{((Consumer<TransactionStatus>)call.getArgument(0)).accept(mock(TransactionStatus.class));return null;}).when(tx).executeWithoutResult(any());
        when(row.getObject(1,UUID.class)).thenReturn(COMMAND);
        when(row.getString(2)).thenReturn("REFUND");
        when(row.getString(3)).thenReturn("UNKNOWN");
        when(row.getString(4)).thenReturn(ACTOR);
        when(row.getString(5)).thenReturn(REASON);
        when(row.getObject(6,UUID.class)).thenReturn(ORG);
        when(row.getString(7)).thenReturn(REMOTE);
        when(row.getBigDecimal(8)).thenReturn(new BigDecimal("120.00"));
        when(row.getString(9)).thenReturn("VERIFICADO");
        when(row.getString(10)).thenReturn("CONFIRMADO_PREPARACION");
        when(row.getObject(12,UUID.class)).thenReturn(LINK);
        when(jdbc.query(contains("FROM supplement_gateway_commands"),any(RowMapper.class),eq(ORDER),eq("REFUND")))
                .thenAnswer(call->List.of(((RowMapper<?>)call.getArgument(1)).mapRow(row,0)));
        when(jdbc.query(contains("WHERE id=?"),any(RowMapper.class),eq(COMMAND)))
                .thenAnswer(call->List.of(((RowMapper<?>)call.getArgument(1)).mapRow(row,0)));
        when(jdbc.queryForObject(contains("SELECT id FROM supplement_payment_links"),eq(UUID.class),eq(ORDER))).thenReturn(LINK);
        when(jdbc.update(contains("SET status='REQUESTED'"),eq(COMMAND))).thenReturn(1);
        when(provider.configured(ORG)).thenReturn(true);
    }

    @Test void explicitUnknownRetryUsesSameCommandAfterAuthoritativeGet() {
        when(provider.lookupCheckoutPayment(ORG,REMOTE)).thenReturn(new HostedPayment(REMOTE,LINK,new BigDecimal("120.00"),"PEN","approved",BigDecimal.ZERO,null,null));
        doThrow(new IllegalStateException("Timeout fixture")).when(provider).refundCheckout(ORG,REMOTE,COMMAND);
        assertEquals("UNKNOWN",service.sandboxAction(ORDER,COMMAND,"REFUND",ACTOR,REASON).status());
        var sequence=inOrder(provider);
        sequence.verify(provider).lookupCheckoutPayment(ORG,REMOTE);
        sequence.verify(provider).refundCheckout(ORG,REMOTE,COMMAND);
        verify(jdbc,never()).update(contains("financial_review_required=false"),any(Object[].class));
    }

    @Test void retryCannotChangeCommandIdentityActorOrReason() {
        assertThrows(ConflictException.class,()->service.sandboxAction(ORDER,UUID.randomUUID(),"REFUND",ACTOR,REASON));
        assertThrows(ConflictException.class,()->service.sandboxAction(ORDER,COMMAND,"REFUND","other@example.test",REASON));
        assertThrows(ConflictException.class,()->service.sandboxAction(ORDER,COMMAND,"REFUND",ACTOR,"Otro motivo"));
        verify(provider,never()).lookupCheckoutPayment(any(),anyString());
        verify(provider,never()).refundCheckout(any(),anyString(),any());
    }

    @Test void changedRemoteAmountNeverPostsARefund() {
        when(provider.lookupCheckoutPayment(ORG,REMOTE)).thenReturn(new HostedPayment(REMOTE,LINK,BigDecimal.ONE,"PEN","approved",BigDecimal.ZERO,null,null));
        service.sandboxAction(ORDER,COMMAND,"REFUND",ACTOR,REASON);
        verify(provider,never()).refundCheckout(any(),anyString(),any());
    }

    @Test void alreadyRefundedRemoteOrderNeverReceivesAnotherPost() {
        when(provider.lookupCheckoutPayment(ORG,REMOTE)).thenReturn(new HostedPayment(REMOTE,LINK,new BigDecimal("120.00"),"PEN","refunded",new BigDecimal("120.00"),null,null));
        service.sandboxAction(ORDER,COMMAND,"REFUND",ACTOR,REASON);
        verify(provider).lookupCheckoutPayment(ORG,REMOTE);
        verify(provider,never()).refundCheckout(any(),anyString(),any());
        verify(jdbc).query(contains("FOR UPDATE OF l"),any(RowMapper.class),eq(LINK),eq(ORG),eq(ORG));
    }

    @Test void concurrentClaimDoesNotDispatchASecondMutation() {
        when(jdbc.update(contains("SET status='REQUESTED'"),eq(COMMAND))).thenReturn(0);
        service.sandboxAction(ORDER,COMMAND,"REFUND",ACTOR,REASON);
        verify(provider,never()).lookupCheckoutPayment(any(),anyString());
        verify(provider,never()).refundCheckout(any(),anyString(),any());
    }

    @Test void anotherFinancialObservationKeepsHoldAndRequiresReview() throws Exception {
        when(row.getBoolean(11)).thenReturn(true);
        assertEquals("REVIEW",service.sandboxAction(ORDER,COMMAND,"REFUND",ACTOR,REASON).status());
        verify(provider,never()).lookupCheckoutPayment(any(),anyString());
        verify(provider,never()).refundCheckout(any(),anyString(),any());
        verify(jdbc,never()).update(contains("financial_review_required=false"),any(Object[].class));
    }
}
