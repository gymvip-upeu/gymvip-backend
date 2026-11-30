package com.gymvip.security;

import com.gymvip.features.memberships.application.MembershipPlanRequestService;
import com.gymvip.features.orders.application.OrderScopeGuard;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class StaffMobileScopeIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired MembershipPlanRequestService requests;
    @Autowired OrderScopeGuard orders;
    @Autowired com.gymvip.features.orders.application.SupplementOrderService supplementOrders;
    @Autowired jakarta.persistence.EntityManager entities;
    UUID organization=UUID.randomUUID(),a=UUID.randomUUID(),b=UUID.randomUUID();
    String member,operator;
    UUID client,plan;
    @BeforeEach void fixture() {
        jdbc.update("INSERT INTO organizations(id,code,name) VALUES (?,?,?)",organization,organization.toString(),"Empresa prueba paneles");
        for(UUID branch:List.of(a,b))jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES (?,?,?,?)",branch,organization,branch.toString(),"Sede prueba");
        client=account(a,"CLIENTE");member=client+"@example.test";
        jdbc.update("INSERT INTO clients(id,first_name,last_name,birth_date,member_code,account_id,branch_id) VALUES (?,'Socio','Prueba',DATE '1990-01-01',?,?,?)",client,"QA-"+client.toString().substring(0,8),client,a);
        UUID operatorId=account(a,"RECEPCION");operator=operatorId+"@example.test";
        plan=UUID.randomUUID();
        jdbc.update("INSERT INTO plans(id,name,duration_days,price_pen,status,organization_id) VALUES (?,'Plan prueba',30,120,'ACTIVO',?)",plan,organization);
    }
    UUID account(UUID branch,String role) {
        UUID id=UUID.randomUUID();
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id) VALUES (?,?,?,?,?)",id,id+"@example.test","unused",organization,branch);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)",id,role);
        return id;
    }
    @AfterEach void clear(){SecurityContextHolder.clearContext();}
    @Test void requestIsIdempotentScopedAndDoesNotActivateMembership() {
        var first=requests.submit(member,plan);
        assertEquals(first.get("id"),requests.submit(member,plan).get("id"));
        assertEquals(1,requests.list(operator).size());
        String other=account(b,"RECEPCION")+"@example.test";
        assertTrue(requests.list(other).isEmpty());
        UUID id=(UUID)first.get("id");
        assertThrows(ConflictException.class,()->requests.review(other,id,"ATENDIDA","No autorizada"));
        requests.review(operator,id,"ATENDIDA","Socio atendido en recepción");
        assertNull(requests.current(member));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM memberships WHERE client_id=?",Integer.class,client));
        assertThrows(ConflictException.class,()->requests.review(operator,id,"ATENDIDA","Duplicada"));
    }
    @Test void foreignPlanCannotBeRequested() {
        UUID foreign=UUID.randomUUID();
        jdbc.update("INSERT INTO organizations(id,code,name) VALUES (?,?,?)",foreign,foreign.toString(),"Ajena");
        UUID foreignPlan=UUID.randomUUID();
        jdbc.update("INSERT INTO plans(id,name,duration_days,price_pen,status,organization_id) VALUES (?,'Plan ajeno',30,120,'ACTIVO',?)",foreignPlan,foreign);
        assertThrows(ResourceNotFoundException.class,()->requests.submit(member,foreignPlan));
    }

    @Test void inactiveOrForeignOwnerBranchReturnsControlledRejection() {
        jdbc.update("UPDATE branches SET status='INACTIVO' WHERE id=?",a);
        assertThrows(ResourceNotFoundException.class,()->requests.submit(member,plan));
        jdbc.update("UPDATE branches SET status='ACTIVO' WHERE id=?",a);
        UUID foreign=UUID.randomUUID();
        jdbc.update("INSERT INTO organizations(id,code,name) VALUES (?,?,?)",foreign,foreign.toString(),"Ajena");
        jdbc.update("UPDATE accounts SET organization_id=? WHERE id=?",foreign,client);
        entities.clear();
        assertThrows(ResourceNotFoundException.class,()->requests.submit(member,plan));
    }
    UUID order(UUID branch,String token) {
        UUID id=UUID.randomUUID();
        jdbc.update("INSERT INTO supplement_orders(id,order_number,client_id,account_id,branch_id,subtotal_pen,total_pen,pickup_token) VALUES (?,?,?,?,?,10,10,?)",id,"QA-"+id.toString().substring(0,8),client,client,branch,token);
        return id;
    }
    @Test void ordersAndPickupTokensCannotCrossBranchEvenWithSameCompany() {
        UUID own=order(a,"own-"+UUID.randomUUID()),foreign=order(b,"foreign-"+UUID.randomUUID());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(operator,"",List.of()));
        assertEquals(List.of(own),orders.ids(null));
        assertDoesNotThrow(()->orders.requireOrder(own));
        assertThrows(ResourceNotFoundException.class,()->orders.requireOrder(foreign));
        String foreignToken=jdbc.queryForObject("SELECT pickup_token FROM supplement_orders WHERE id=?",String.class,foreign);
        assertThrows(ResourceNotFoundException.class,()->orders.requireToken(foreignToken));
    }
    @Test void pickupTicketIsMappedBeforeJdbcResultSetClosesAndDeliveryCannotRepeat() {
        String token="ticket-"+UUID.randomUUID();
        UUID id=order(a,token);
        jdbc.update("UPDATE supplement_orders SET order_status='LISTO_PARA_RETIRO',payment_status='VERIFICADO',fulfillment_status='LISTO',pickup_token_issued_at_utc=CURRENT_TIMESTAMP WHERE id=?",id);
        var ticket=supplementOrders.inspectPickupToken(token);
        assertEquals(token,ticket.pickupToken());
        assertFalse(ticket.isConsumed());
        assertEquals("ENTREGADO",supplementOrders.fulfillOrderDelivery(token,operator,"Entrega de prueba").fulfillmentStatus());
        assertThrows(ConflictException.class,()->supplementOrders.fulfillOrderDelivery(token,operator,"Repetida"));
    }

    @Test void legacyOrderUsesOwnersRegisteredBranchAndRetainsStatusNormalization() {
        UUID legacy=order(null,"legacy-"+UUID.randomUUID());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(operator,"",List.of()));
        assertEquals(List.of(legacy),orders.ids("  todos "));
        String status=jdbc.queryForObject("SELECT order_status FROM supplement_orders WHERE id=?",String.class,legacy);
        assertEquals(List.of(legacy),orders.ids(" "+status.toLowerCase(Locale.ROOT)+" "));
        assertDoesNotThrow(()->orders.requireOrder(legacy));
        String other=account(b,"RECEPCION")+"@example.test";
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(other,"",List.of()));
        assertTrue(orders.ids(null).isEmpty());
        assertThrows(ResourceNotFoundException.class,()->orders.requireOrder(legacy));
    }

    @Test void platformAdministratorMustSelectCompanyAndMayThenInspectItsOrders() {
        UUID own=order(a,"platform-"+UUID.randomUUID());
        String platform=account(a,"SUPER_ADMIN")+"@example.test";
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(platform,"",List.of()));
        assertThrows(IllegalArgumentException.class,()->orders.ids(null));
        assertEquals(List.of(own),orders.ids(null,organization,a));
        assertDoesNotThrow(()->orders.requireOrder(own,organization,a));
        assertTrue(orders.ids(null,organization,b).isEmpty());
    }

    @Test void defaultCompanyLegacyFallbackNeverImportsUnassignedForeignOrders() {
        UUID legacyAccount=UUID.randomUUID(),legacyClient=UUID.randomUUID(),legacyOrder=UUID.randomUUID();
        jdbc.update("INSERT INTO accounts(id,email,password_hash) VALUES (?,?,'unused')",legacyAccount,legacyAccount+"@example.test");
        jdbc.update("INSERT INTO clients(id,first_name,last_name,birth_date,member_code,account_id) VALUES (?,'Legacy','Default',DATE '1990-01-01',?,?)",legacyClient,"LEG-"+legacyClient.toString().substring(0,8),legacyAccount);
        jdbc.update("INSERT INTO supplement_orders(id,order_number,client_id,account_id,subtotal_pen,total_pen) VALUES (?,?,?,?,10,10)",legacyOrder,"LEG-"+legacyOrder.toString().substring(0,8),legacyClient,legacyAccount);
        UUID unresolved=order(null,"foreign-unassigned-"+UUID.randomUUID());
        jdbc.update("UPDATE clients SET branch_id=NULL WHERE id=?",client);
        jdbc.update("UPDATE accounts SET primary_branch_id=NULL WHERE id=?",client);
        UUID localOperator=account(a,"RECEPCION");
        jdbc.update("UPDATE accounts SET organization_id=?,primary_branch_id=? WHERE id=?",TenantScopeResolver.DEFAULT_ORG_ID,TenantScopeResolver.DEFAULT_BRANCH_ID,localOperator);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(localOperator+"@example.test","",List.of()));
        assertTrue(orders.ids(null).contains(legacyOrder));
        assertFalse(orders.ids(null).contains(unresolved));
        assertThrows(ResourceNotFoundException.class,()->orders.requireOrder(unresolved));
    }

    @Test void manualCleanupOnlyExpiresOrdersFromTheAuthorizedBranch() {
        UUID own=order(a,"expire-own-"+UUID.randomUUID()),foreign=order(b,"expire-other-"+UUID.randomUUID());
        jdbc.update("UPDATE supplement_orders SET stock_reserved=true,stock_released=false,payment_status='PENDIENTE',reservation_expires_at_utc=CURRENT_TIMESTAMP-INTERVAL '1 hour' WHERE id IN (?,?)",own,foreign);
        int count=supplementOrders.releaseExpiredReservations(new TenantScopeResolver.OperationalScope(organization,a));
        assertEquals(1,count);
        assertEquals("EXPIRADO",jdbc.queryForObject("SELECT order_status FROM supplement_orders WHERE id=?",String.class,own));
        assertFalse(jdbc.queryForObject("SELECT stock_released FROM supplement_orders WHERE id=?",Boolean.class,foreign));
    }
}
