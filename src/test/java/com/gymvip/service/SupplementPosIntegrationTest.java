package com.gymvip.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"comms.push.enabled=false","GYMVIP_POS_SANDBOX_ENABLED=true"})
@AutoConfigureMockMvc
class SupplementPosIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    UUID org=UUID.randomUUID(),branch=UUID.randomUUID(),otherBranch=UUID.randomUUID();
    UUID actor=UUID.randomUUID(),member=UUID.randomUUID(),client=UUID.randomUUID(),product=UUID.randomUUID(),foreignProduct=UUID.randomUUID();
    UUID cashRegister;
    String staffEmail=actor+"@example.test",memberEmail=member+"@example.test";
    @BeforeEach void fixture()throws Exception{
        jdbc.update("INSERT INTO organizations(id,code,name) VALUES(?,?,?)",org,org.toString(),"POS QA");
        for(UUID id:List.of(branch,otherBranch))jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES(?,?,?,?)",id,org,id.toString(),"Sede POS QA");
        account(actor,staffEmail,"RECEPCION");account(member,memberEmail,"CLIENTE");
        jdbc.update("INSERT INTO clients(id,account_id,branch_id,member_code,first_name,last_name,birth_date) VALUES(?,?,?,?,'Socio','POS',DATE '1990-01-01')",client,member,branch,client.toString().substring(0,16));
        for(UUID id:List.of(product,foreignProduct))jdbc.update("INSERT INTO supplements(id,branch_id,name,brand,category,presentation,net_content,description,price_pen,availability,published,stock,created_at_utc,updated_at_utc) VALUES(?,?,?,'QA','OTROS','Unidad','1','Sintetico',14,'DISPONIBLE',true,5,NOW(),NOW())",id,id.equals(product)?branch:otherBranch,id.toString());
        String opened=mvc.perform(post("/api/v1/finance/cash-registers/open")
            .param("organizationId",org.toString()).param("branchId",branch.toString())
            .with(user(staffEmail).authorities(new SimpleGrantedAuthority("ROLE_RECEPCION"),new SimpleGrantedAuthority("payments.create")))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(Map.of(
                "requestId",UUID.randomUUID(),"openingPen",0,"notes","Apertura sintética POS QA"))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ABIERTA"))
            .andExpect(jsonPath("$.revision").value(0)).andReturn().getResponse().getContentAsString();
        cashRegister=UUID.fromString(json.readTree(opened).path("registerId").asText());
        assertEquals("SANDBOX",jdbc.queryForObject("SELECT payment_environment FROM cash_registers WHERE id=?",String.class,cashRegister));
    }
    void account(UUID id,String email,String role){
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id) VALUES(?,?,'unused',?,?)",id,email,org,branch);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES(?,?)",id,role);
    }
    Map<String,Object> request(UUID requestId,UUID selectedProduct,int quantity){
        return Map.of("requestId",requestId,"clientId",client,"items",List.of(Map.of("supplementId",selectedProduct,"quantity",quantity)),"customerNotes","Venta sintetica");
    }
    ResultActions submit(Map<String,Object> body,String role,String... permissions)throws Exception{
        List<String> auth=new ArrayList<>(List.of("ROLE_"+role));auth.addAll(List.of(permissions));
        return mvc.perform(post("/api/v1/admin/orders/pos").param("organizationId",org.toString()).param("branchId",branch.toString())
            .with(user(staffEmail).authorities(auth.stream().map(SimpleGrantedAuthority::new).toList()))
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body)));
    }
    ResultActions submit(Map<String,Object> body)throws Exception{return submit(body,"RECEPCION","orders.dispatch","payments.create");}
    @Test @Transactional
    void posReservesOnceKeepsBuyerAndStaffSeparateAndDoesNotTouchMemberCart()throws Exception{
        UUID cart=UUID.randomUUID();
        jdbc.update("INSERT INTO member_carts(id,account_id) VALUES(?,?)",cart,member);
        jdbc.update("INSERT INTO member_cart_items(id,cart_id,supplement_id,quantity) VALUES(?,?,?,1)",UUID.randomUUID(),cart,product);
        var body=request(UUID.randomUUID(),product,2);
        String response=submit(body).andExpect(status().isCreated()).andExpect(jsonPath("$.paymentMethod").value("EFECTIVO_MOSTRADOR"))
            .andExpect(jsonPath("$.paymentStatus").value("PENDIENTE")).andExpect(jsonPath("$.orderStatus").value("PENDIENTE_PAGO"))
            .andExpect(jsonPath("$.totalPen").value(28)).andExpect(jsonPath("$.paymentEnvironment").value("SANDBOX")).andReturn().getResponse().getContentAsString();
        UUID order=UUID.fromString(json.readTree(response).path("id").asText());
        submit(body).andExpect(status().isCreated()).andExpect(jsonPath("$.id").value(order.toString()));
        assertEquals(3,jdbc.queryForObject("SELECT stock FROM supplements WHERE id=?",Integer.class,product));
        assertEquals(member,jdbc.queryForObject("SELECT account_id FROM supplement_orders WHERE id=?",UUID.class,order));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM supplement_order_audit WHERE order_id=? AND action='ORDER_CREATED' AND actor=?",Integer.class,order,staffEmail));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM member_cart_items WHERE cart_id=?",Integer.class,cart));
        assertEquals(cashRegister,jdbc.queryForObject("SELECT cash_register_id FROM supplement_pos_commands WHERE order_id=?",UUID.class,order));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM cash_movements WHERE cash_register_id=?",Integer.class,cashRegister));
        var staffAuth=user(staffEmail).authorities(new SimpleGrantedAuthority("ROLE_RECEPCION"),new SimpleGrantedAuthority("orders.dispatch"),new SimpleGrantedAuthority("payments.read"),new SimpleGrantedAuthority("payments.create"));
        mvc.perform(post("/api/v1/admin/orders/{id}/ready-for-pickup",order).with(staffAuth)).andExpect(status().isConflict());
        mvc.perform(post("/api/v1/admin/orders/{id}/approve-payment",order).with(staffAuth).contentType(MediaType.APPLICATION_JSON)
            .content("{\"verifiedAmountPen\":28}")).andExpect(status().isOk()).andExpect(jsonPath("$.paymentStatus").value("VERIFICADO"));
        mvc.perform(post("/api/v1/admin/orders/{id}/ready-for-pickup",order).with(staffAuth)).andExpect(status().isOk());
        String ticket=mvc.perform(get("/api/v1/member-app/orders/{id}/pickup-ticket",order).with(user(memberEmail).roles("CLIENTE")))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String token=json.readTree(ticket).path("pickupToken").asText();
        mvc.perform(post("/api/v1/admin/orders/pickup/{token}/deliver",token).with(staffAuth)).andExpect(status().isOk());
        mvc.perform(post("/api/v1/admin/orders/pickup/{token}/deliver",token).with(staffAuth)).andExpect(status().isConflict());
        assertEquals(3,jdbc.queryForObject("SELECT stock FROM supplements WHERE id=?",Integer.class,product));
    }
    @Test void sameCommandCannotChangeItsPayload()throws Exception{
        UUID command=UUID.randomUUID();submit(request(command,product,1)).andExpect(status().isCreated());
        submit(request(command,product,2)).andExpect(status().isConflict());
        assertEquals(4,jdbc.queryForObject("SELECT stock FROM supplements WHERE id=?",Integer.class,product));
    }
    @Test void simultaneousRetryCreatesOneOrderAndOneReservation()throws Exception{
        var body=request(UUID.randomUUID(),product,1);
        var start=new CountDownLatch(1);
        var pool=Executors.newFixedThreadPool(2);
        try{
            List<Future<String>> responses=new ArrayList<>();
            for(int i=0;i<2;i++)responses.add(pool.submit(()->{
                start.await();
                String response=submit(body).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
                return json.readTree(response).path("id").asText();
            }));
            start.countDown();
            assertEquals(responses.get(0).get(60,TimeUnit.SECONDS),responses.get(1).get(60,TimeUnit.SECONDS));
            assertEquals(4,jdbc.queryForObject("SELECT stock FROM supplements WHERE id=?",Integer.class,product));
            assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM supplement_orders WHERE client_id=?",Integer.class,client));
            assertEquals(cashRegister,jdbc.queryForObject("SELECT cash_register_id FROM supplement_pos_commands WHERE actor_account_id=?",UUID.class,actor));
            assertEquals(1,jdbc.queryForObject("SELECT revision FROM cash_registers WHERE id=?",Integer.class,cashRegister));
        }finally{pool.shutdownNow();}
    }
    @Test void anotherCompanyAndAnotherStaffBranchCannotOperate()throws Exception{
        var body=request(UUID.randomUUID(),product,1);
        var identity=user(staffEmail).authorities(new SimpleGrantedAuthority("ROLE_RECEPCION"),new SimpleGrantedAuthority("orders.dispatch"),new SimpleGrantedAuthority("payments.create"));
        mvc.perform(post("/api/v1/admin/orders/pos").param("organizationId",UUID.randomUUID().toString()).param("branchId",branch.toString())
            .with(identity).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body))).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/admin/orders/pos").param("organizationId",org.toString()).param("branchId",otherBranch.toString())
            .with(identity).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body))).andExpect(status().isForbidden());
        assertEquals(5,jdbc.queryForObject("SELECT stock FROM supplements WHERE id=?",Integer.class,product));
    }
    @Test void productFromAnotherBranchNeverChangesStock()throws Exception{
        submit(request(UUID.randomUUID(),foreignProduct,1)).andExpect(status().isConflict());
        assertEquals(5,jdbc.queryForObject("SELECT stock FROM supplements WHERE id=?",Integer.class,foreignProduct));
    }
    @Test void branchManagerWithCorporateRoleKeepsItsPrimaryBranchRestriction()throws Exception{
        jdbc.update("DELETE FROM account_roles WHERE account_id=?",actor);
        for(String role:List.of("GERENTE_SEDE","ADMIN"))jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES(?,?)",actor,role);
        var identity=user(staffEmail).authorities(new SimpleGrantedAuthority("ROLE_ADMIN"),new SimpleGrantedAuthority("ROLE_GERENTE_SEDE"),new SimpleGrantedAuthority("orders.dispatch"),new SimpleGrantedAuthority("payments.create"));
        mvc.perform(post("/api/v1/admin/orders/pos").param("organizationId",org.toString()).param("branchId",otherBranch.toString())
            .with(identity).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(request(UUID.randomUUID(),foreignProduct,1)))).andExpect(status().isForbidden());
        submit(request(UUID.randomUUID(),product,1),"ADMIN","orders.dispatch","payments.create").andExpect(status().isCreated());
    }
    @Test void anotherBranchMemberAndUnlinkedMemberAreRejected()throws Exception{
        jdbc.update("UPDATE clients SET branch_id=? WHERE id=?",otherBranch,client);
        submit(request(UUID.randomUUID(),product,1)).andExpect(status().isNotFound());
        jdbc.update("UPDATE clients SET branch_id=?,account_id=NULL WHERE id=?",branch,client);
        submit(request(UUID.randomUUID(),product,1)).andExpect(status().isNotFound());
    }
    @Test void legacyMemberUsesRegisteredBranchWithoutInventingACompany()throws Exception{
        jdbc.update("UPDATE accounts SET organization_id=NULL WHERE id=?",member);
        submit(request(UUID.randomUUID(),product,1)).andExpect(status().isCreated());
        jdbc.update("UPDATE clients SET branch_id=NULL WHERE id=?",client);
        submit(request(UUID.randomUUID(),product,1)).andExpect(status().isCreated());
        jdbc.update("UPDATE accounts SET primary_branch_id=NULL WHERE id=?",member);
        submit(request(UUID.randomUUID(),product,1)).andExpect(status().isNotFound());
    }
    @Test void permissionsAndOperationalRoleAreBothRequired()throws Exception{
        var body=request(UUID.randomUUID(),product,1);
        submit(body,"RECEPCION","orders.dispatch").andExpect(status().isForbidden());
        submit(body,"CLIENTE","orders.dispatch","payments.create").andExpect(status().isForbidden());
        submit(body,"SUPER_ADMIN","orders.dispatch","payments.create").andExpect(status().isForbidden());
    }
    @Test void invalidQuantityAndDuplicateLinesAreRejected()throws Exception{
        submit(request(UUID.randomUUID(),product,21)).andExpect(status().isBadRequest());
        var body=new HashMap<>(request(UUID.randomUUID(),product,1));
        body.put("items",List.of(Map.of("supplementId",product,"quantity",1),Map.of("supplementId",product,"quantity",1)));
        submit(body).andExpect(status().isBadRequest());
    }
    @Test void promotionIsPricedByServer()throws Exception{
        jdbc.update("INSERT INTO supplement_promotions(id,supplement_id,name,description,conditions,reference_price_pen,offer_price_pen,start_date,end_date,enabled,created_at_utc,updated_at_utc) VALUES(?,?,'QA oferta','Sintetica','QA',14,10,CURRENT_DATE-1,CURRENT_DATE+1,true,NOW(),NOW())",UUID.randomUUID(),product);
        submit(request(UUID.randomUUID(),product,2)).andExpect(status().isCreated()).andExpect(jsonPath("$.subtotalPen").value(28))
            .andExpect(jsonPath("$.discountPen").value(8)).andExpect(jsonPath("$.totalPen").value(20));
    }
    @Test void failedReservationRollsBackEveryLineAndItsCommand()throws Exception{
        if(product.compareTo(foreignProduct)>0){
            UUID swap=product;product=foreignProduct;foreignProduct=swap;
            jdbc.update("UPDATE supplements SET branch_id=? WHERE id=?",branch,product);
            jdbc.update("UPDATE supplements SET branch_id=? WHERE id=?",otherBranch,foreignProduct);
        }
        var body=new HashMap<>(request(UUID.randomUUID(),product,1));
        body.put("items",List.of(Map.of("supplementId",product,"quantity",1),Map.of("supplementId",foreignProduct,"quantity",1)));
        submit(body).andExpect(status().isConflict());
        assertEquals(5,jdbc.queryForObject("SELECT stock FROM supplements WHERE id=?",Integer.class,product));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM supplement_pos_commands WHERE actor_account_id=?",Integer.class,actor));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM supplement_stock_movements WHERE supplement_id=?",Integer.class,product));
    }
    @ParameterizedTest
    @ValueSource(strings={"ADMIN","ADMIN_EMPRESA","GERENTE","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION","CAJERO"})
    void canonicalAndHistoricalCashRolesRetainScopedAccess(String role)throws Exception{
        jdbc.update("DELETE FROM account_roles WHERE account_id=?",actor);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES(?,?)",actor,role);
        submit(request(UUID.randomUUID(),product,1),role,"orders.dispatch","payments.create").andExpect(status().isCreated());
    }
    @AfterEach void cleanup(){
        // The payment lifecycle joins this test transaction; rollback preserves the
        // append-only receipt/cash guards instead of deleting financial history.
        if(TestTransaction.isActive())return;
        jdbc.update("DELETE FROM supplement_orders WHERE client_id=?",client);
        jdbc.update("DELETE FROM supplement_pos_commands WHERE actor_account_id=?",actor);
        jdbc.update("DELETE FROM cash_operation_commands WHERE actor_account_id=?",actor);
        jdbc.update("DELETE FROM cash_registers WHERE id=?",cashRegister);
        jdbc.update("DELETE FROM supplement_stock_movements WHERE supplement_id IN (?,?)",product,foreignProduct);
        jdbc.update("DELETE FROM member_carts WHERE account_id=?",member);
        jdbc.update("DELETE FROM notification_outbox WHERE recipient=?",client.toString());
        jdbc.update("DELETE FROM supplement_promotions WHERE supplement_id IN (?,?)",product,foreignProduct);
        jdbc.update("DELETE FROM supplements WHERE id IN (?,?)",product,foreignProduct);
        jdbc.update("DELETE FROM clients WHERE id=?",client);
        jdbc.update("DELETE FROM accounts WHERE id IN (?,?)",actor,member);
        jdbc.update("DELETE FROM branches WHERE id IN (?,?)",branch,otherBranch);
        jdbc.update("DELETE FROM organizations WHERE id=?",org);
    }
}
