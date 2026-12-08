package com.gymvip.service.payment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.integration.MercadoPagoSandboxClient;
import com.gymvip.integration.PaymentGatewayProvider.HostedCheckout;
import com.gymvip.integration.PaymentGatewayProvider.HostedPayment;
import com.gymvip.security.PermissionCatalog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties="comms.push.enabled=false")
@AutoConfigureMockMvc
class OrdersPickupWebIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @MockitoBean MercadoPagoSandboxClient provider;

    private final UUID organization=UUID.randomUUID(),branch=UUID.randomUUID(),product=UUID.randomUUID();
    private final UUID member=UUID.randomUUID(),staff=UUID.randomUUID(),client=UUID.randomUUID();
    private final String memberEmail=member+"@example.test",staffEmail=staff+"@example.test";
    private final String remote="ORDTST"+UUID.randomUUID().toString().replace("-","").toUpperCase(java.util.Locale.ROOT);
    private final BigDecimal amount=new BigDecimal("28.00");
    private static final String MEMBER="/api/v1/member-app", ADMIN="/api/v1/admin/orders";

    @BeforeEach void createFixture() {
        // The checkout suspends the caller transaction. Both the HTTP requests and the provider double see committed data.
        jdbc.update("INSERT INTO organizations(id,code,name) VALUES(?,?,?)",organization,organization.toString(),"Orders QA");
        jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES(?,?,?,?)",branch,organization,branch.toString(),"Sede QA");
        account(member,memberEmail,"CLIENTE");
        account(staff,staffEmail,"RECEPCION");
        jdbc.update("""
                INSERT INTO clients(id,account_id,branch_id,member_code,first_name,last_name,birth_date)
                VALUES (?,?,?,?,'Socio','QA',DATE '1990-01-01')
                """,client,member,branch,client.toString().substring(0,16));
        jdbc.update("""
                INSERT INTO supplements(id,branch_id,name,brand,category,presentation,net_content,description,
                    price_pen,availability,published,stock,created_at_utc,updated_at_utc)
                VALUES(?,?,?,'QA','OTROS','Unidad','1','Producto de prueba',14,'DISPONIBLE',true,5,NOW(),NOW())
                """,product,branch,product.toString());
        when(provider.configured(organization)).thenReturn(true);
        when(provider.createCheckout(eq(organization),any(UUID.class),eq(amount),any()))
                .thenAnswer(invocation->{
                    assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                    return new HostedCheckout(remote,"https://checkout.example.invalid/"+remote);
                });
    }

    @Test void verifiedOrdersPaymentEnablesOnePickupWithoutDebitingStockTwice() throws Exception {
        mvc.perform(put(MEMBER+"/cart").with(memberUser()).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("supplementId",product,"quantity",2))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalQuantity").value(2));

        var checkout=json.writeValueAsBytes(Map.of("provider","MERCADOPAGO_SANDBOX","idempotencyKey",UUID.randomUUID().toString()));
        var first=body(checkout(checkout).andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.paymentEnvironment").value("SANDBOX"))
                .andExpect(jsonPath("$.url").value("https://checkout.example.invalid/"+remote)));
        UUID link=UUID.fromString(first.path("id").asText()), order=UUID.fromString(first.path("orderId").asText());
        checkout(checkout).andExpect(jsonPath("$.id").value(link.toString())).andExpect(jsonPath("$.orderId").value(order.toString()));
        verify(provider).createCheckout(eq(organization),eq(link),eq(amount),any());
        inventory(3,2);
        var observations=new AtomicInteger();
        when(provider.lookupCheckoutPayment(organization,remote)).thenAnswer(invocation->{
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return proof(link,observations.getAndIncrement()==0 ? "created" : "approved");
        });
        reconcile(order).andExpect(jsonPath("$.status").value("PENDING"));
        mvc.perform(post(ADMIN+"/{id}/ready-for-pickup",order).with(staffUser())).andExpect(status().isConflict());
        for(int i=0;i<2;i++) reconcile(order).andExpect(jsonPath("$.status").value("PAID"));
        verify(provider,times(3)).lookupCheckoutPayment(organization,remote);
        mvc.perform(get(MEMBER+"/orders/{id}",order).with(memberUser())).andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentStatus").value("VERIFICADO"))
                .andExpect(jsonPath("$.orderStatus").value("CONFIRMADO_PREPARACION"));
        mvc.perform(post(ADMIN+"/{id}/ready-for-pickup",order).with(staffUser())).andExpect(status().isOk())
                .andExpect(jsonPath("$.orderStatus").value("LISTO_PARA_RETIRO"));
        var ticket=body(mvc.perform(get(MEMBER+"/orders/{id}/pickup-ticket",order).with(memberUser())).andExpect(status().isOk()));
        assertEquals("SANDBOX",ticket.path("paymentEnvironment").asText());
        String token=ticket.path("pickupToken").asText();
        assertFalse(token.isBlank());
        mvc.perform(post(ADMIN+"/pickup/{token}/deliver",token).with(staffUser())).andExpect(status().isOk())
                .andExpect(jsonPath("$.fulfillmentStatus").value("ENTREGADO"));
        mvc.perform(post(ADMIN+"/pickup/{token}/deliver",token).with(staffUser())).andExpect(status().isConflict());
        inventory(3,0);
        assertEquals(1,jdbc.queryForObject("""
                SELECT COUNT(*) FROM supplement_gateway_events WHERE order_id=? AND result='APPLIED' AND payment_status='approved'
                """,Integer.class,order));
        assertEquals(1,jdbc.queryForObject("""
                SELECT COUNT(*) FROM supplement_stock_movements WHERE supplement_id=? AND movement_type='SALIDA'
                  AND quantity=2 AND previous_stock=5 AND new_stock=3
                """,Integer.class,product));
        assertEquals(1,jdbc.queryForObject("""
                SELECT COUNT(*) FROM supplement_order_audit WHERE order_id=? AND action='ORDER_FULFILLED_DELIVERED' AND actor=?
                """,Integer.class,order,staffEmail));
    }

    private ResultActions checkout(byte[] request) throws Exception {
        return mvc.perform(post(MEMBER+"/orders/checkout-digital").with(memberUser()).contentType(MediaType.APPLICATION_JSON)
                .content(request)).andExpect(status().isOk());
    }
    private ResultActions reconcile(UUID order) throws Exception {
        return mvc.perform(post(ADMIN+"/{id}/sandbox-reconcile",order).with(staffUser())).andExpect(status().isOk());
    }
    private void inventory(int available,int reserved) throws Exception {
        mvc.perform(get("/api/v1/enterprise/ops/inventory").param("branchId",branch.toString()).with(staffUser()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].supplement_id").value(product.toString()))
                .andExpect(jsonPath("$[0].stock_available").value(available))
                .andExpect(jsonPath("$[0].stock_reserved").value(reserved));
    }
    private HostedPayment proof(UUID link,String status) {
        return new HostedPayment(remote,link,amount,"PEN",status,BigDecimal.ZERO,null,null);
    }
    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }
    private RequestPostProcessor memberUser() {return user(memberEmail).roles("CLIENTE");}
    private RequestPostProcessor staffUser() {
        var authorities=new ArrayList<SimpleGrantedAuthority>();
        authorities.add(new SimpleGrantedAuthority("ROLE_RECEPCION"));
        PermissionCatalog.resolvePermissions(List.of("RECEPCION")).forEach(permission->authorities.add(new SimpleGrantedAuthority(permission)));
        return user(staffEmail).authorities(authorities);
    }
    private void account(UUID id,String email,String role) {
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id) VALUES(?,?,'unused',?,?)",
                id,email,organization,branch);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES(?,?)",id,role);
    }
    @AfterEach void removeFixture() {
        // Verified financial evidence is immutable. Keep this uniquely named fixture until the
        // disposable QA schema is removed; deleting its parent would violate the ledger contract.
        if (jdbc.queryForObject("SELECT COUNT(*) FROM order_payment_receipts WHERE organization_id=?",Integer.class,organization)>0)
            return;
        jdbc.update("DELETE FROM supplement_gateway_events WHERE organization_id=?",organization);
        jdbc.update("DELETE FROM supplement_payment_links WHERE organization_id=?",organization);
        jdbc.update("DELETE FROM supplement_orders WHERE account_id=?",member);
        jdbc.update("DELETE FROM supplement_stock_movements WHERE supplement_id=?",product);
        jdbc.update("DELETE FROM member_carts WHERE account_id=?",member);
        jdbc.update("DELETE FROM notification_outbox WHERE recipient=?",client.toString());
        jdbc.update("DELETE FROM supplements WHERE id=?",product);
        jdbc.update("DELETE FROM clients WHERE id=?",client);
        jdbc.update("DELETE FROM accounts WHERE id IN (?,?)",member,staff);
        jdbc.update("DELETE FROM branches WHERE id=?",branch);
        jdbc.update("DELETE FROM organizations WHERE id=?",organization);
    }
}
