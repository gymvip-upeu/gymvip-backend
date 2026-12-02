package com.gymvip.service;

import com.gymvip.dto.SupplementOrderDtos.OrderDetailDto;
import com.gymvip.dto.SupplementOrderDtos.OrderItemDto;
import com.gymvip.exception.ConflictException;
import com.gymvip.service.SupplementOrderDocumentService.PaymentReceipt;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.math.BigDecimal;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SupplementOrderDocumentServiceTest {
    @Test void anUnverifiedOrderCannotProduceAPaymentReceipt() {
        var orders=mock(SupplementOrderService.class);var jdbc=mock(JdbcTemplate.class);
        var unpaid=mock(OrderDetailDto.class);UUID id=UUID.randomUUID();
        when(orders.getOrderForClient("member@example.test",id)).thenReturn(unpaid);
        assertThrows(ConflictException.class,()->new SupplementOrderDocumentService(orders,jdbc).ownReceipt("member@example.test",id));
        verifyNoInteractions(jdbc);
    }
    @Test void printableReceiptEscapesContentAndNeverClaimsTaxAcceptanceOrEmbedsPickupSecrets() {
        var item=new OrderItemDto(UUID.randomUUID(),UUID.randomUUID(),"<script>attack()</script>","brand","jar",null,
                new BigDecimal("20.00"),new BigDecimal("18.00"),"offer",2,new BigDecimal("36.00"));
        var receipt=new PaymentReceipt(UUID.randomUUID(),"ORD-QA","Seller <Gym>","20123456789","Main & North","Address",
                "Customer","DNI ***123","2026-12-02T12:00:00Z","TARJETA_PASARELA","mp_test_123456","VERIFICADO",
                new BigDecimal("40.00"),new BigDecimal("4.00"),new BigDecimal("36.00"),new BigDecimal("36.00"),
                false,"LISTO","NOT_ISSUED","Constancia interna, no es comprobante SUNAT",List.of(item),"SANDBOX");
        String html=SupplementOrderDocumentService.printable(receipt);
        assertFalse(html.contains("<script>"));assertTrue(html.contains("&lt;script&gt;"));
        assertTrue(html.contains("Entorno: SANDBOX"));assertTrue(html.contains("NO EMITIDO (NOT_ISSUED)"));assertFalse(html.contains("rtk_"));
        assertTrue(html.contains("S/ 4.00"));assertTrue(html.contains("Main &amp; North"));
    }
}
