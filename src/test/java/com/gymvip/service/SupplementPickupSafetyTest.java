package com.gymvip.service;

import com.gymvip.exception.ConflictException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.time.*;
import java.sql.ResultSet;
import java.math.BigDecimal;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.junit.jupiter.api.Assertions.*;

class SupplementPickupSafetyTest {
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final UUID orderId=UUID.randomUUID(),clientId=UUID.randomUUID();
    private final SupplementOrderService service=new SupplementOrderService(jdbc,mock(MemberWorkspaceService.class),
            Clock.fixed(Instant.parse("2026-12-02T12:00:00Z"),ZoneOffset.UTC));

    private void fixture(String order,String payment,String fulfillment) throws Exception {
        ResultSet locked=mock(ResultSet.class),delivered=mock(ResultSet.class);
        when(locked.getObject("id",UUID.class)).thenReturn(orderId);
        when(locked.getObject("client_id",UUID.class)).thenReturn(clientId);
        when(locked.getString("order_number")).thenReturn("ORD-QA");
        when(locked.getString("order_status")).thenReturn(order);
        when(locked.getString("payment_status")).thenReturn(payment);
        when(locked.getString("fulfillment_status")).thenReturn(fulfillment);
        when(locked.getTimestamp("pickup_token_issued_at_utc")).thenReturn(java.sql.Timestamp.from(Instant.parse("2026-12-02T12:00:00Z")));
        when(jdbc.query(contains("WHERE pickup_token = ?"),any(RowMapper.class),eq("rtk_test_only")))
            .thenAnswer(call->List.of(((RowMapper<?>)call.getArgument(1)).mapRow(locked,0)));
        when(delivered.getObject("id",UUID.class)).thenReturn(orderId);
        when(delivered.getString("order_number")).thenReturn("ORD-QA");
        when(delivered.getString("order_status")).thenReturn("ENTREGADO");
        when(delivered.getString("payment_status")).thenReturn("VERIFICADO");
        when(delivered.getString("fulfillment_status")).thenReturn("ENTREGADO");
        when(delivered.getBigDecimal(anyString())).thenReturn(BigDecimal.TEN);
        when(jdbc.query(contains("FROM supplement_orders o"),any(RowMapper.class),eq(orderId)))
            .thenAnswer(call->List.of(((RowMapper<?>)call.getArgument(1)).mapRow(delivered,0)));
    }
    @ParameterizedTest
    @CsvSource({"LISTO_PARA_RETIRO,PENDIENTE,LISTO", "LISTO_PARA_RETIRO,DEVUELTO,LISTO",
      "LISTO_PARA_RETIRO,RECHAZADO,LISTO", "CANCELADO,VERIFICADO,LISTO", "EXPIRADO,VERIFICADO,LISTO",
      "LISTO_PARA_RETIRO,VERIFICADO,ANULADO", "CONFIRMADO_PREPARACION,VERIFICADO,LISTO"})
    void deliveryRequiresCurrentVerifiedPaymentAndBothReadyStates(String order,String payment,String fulfillment) throws Exception {
        fixture(order,payment,fulfillment);
        assertThrows(ConflictException.class,()->service.fulfillOrderDelivery("rtk_test_only","staff@example.test",null));
        verify(jdbc,never()).update(anyString(),any(Object[].class));
    }
    @Test void verifiedReadyOrderReallyCanBeDeliveredWithTheSameJdbcMapping() throws Exception {
        fixture("LISTO_PARA_RETIRO","VERIFICADO","LISTO");
        assertEquals("ENTREGADO",service.fulfillOrderDelivery("rtk_test_only","staff@example.test",null).orderStatus());
        verify(jdbc).update(contains("order_status = 'ENTREGADO', fulfillment_status = 'ENTREGADO'"),
            any(LocalDateTime.class),eq("staff@example.test"),any(LocalDateTime.class),any(LocalDateTime.class),eq(orderId));
    }
}
