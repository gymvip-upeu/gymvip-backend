package com.gymvip.service;

import com.gymvip.dto.MembershipTransfer.*;
import com.gymvip.exception.ConflictException;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import static org.junit.jupiter.api.Assertions.*;

/** Committed synthetic fixtures make separate transactional worker connections exercise real PostgreSQL locks. */
@SpringBootTest
class MembershipTransferConcurrencyIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired MembershipTransferService service;
    final UUID org=UUID.randomUUID(),origin=UUID.randomUUID(),destination=UUID.randomUUID(),account=UUID.randomUUID(),
        manager=UUID.randomUUID(),client=UUID.randomUUID(),membership=UUID.randomUUID(),plan=UUID.randomUUID(),version=UUID.randomUUID(),period=UUID.randomUUID();
    String email(){return account+"@example.test";}
    String managerEmail(){return manager+"@example.test";}
    @BeforeEach void fixture(){
        jdbc.update("INSERT INTO organizations(id,code,name) VALUES (?,?,'Concurrent transfer company')",org,org.toString());
        for(UUID branch:List.of(origin,destination))jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES (?,?,?,'Concurrent branch')",branch,org,branch.toString());
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id,status,must_change_password) VALUES (?,?,'unused-fixture',?,?,'ACTIVO',false)",account,email(),org,origin);
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,status,must_change_password) VALUES (?,?,'unused-fixture',?,'ACTIVO',false)",manager,managerEmail(),org);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,'CLIENTE'),(?,'ADMIN_EMPRESA')",account,manager);
        jdbc.update("INSERT INTO clients(id,first_name,last_name,birth_date,member_code,account_id,branch_id) VALUES (?,'Concurrent','Fixture',DATE '1990-01-01',?,?,?)",client,"QA-"+client.toString().substring(0,20),account,origin);
        jdbc.update("INSERT INTO plans(id,name,duration_days,price_pen,organization_id,transfer_allowed) VALUES (?,?,30,100,?,true)",plan,plan.toString(),org);
        jdbc.update("INSERT INTO plan_versions(id,plan_id,version_number,name,duration_days,price_pen) VALUES (?,?,1,?,30,100)",version,plan,plan.toString());
        jdbc.update("INSERT INTO memberships(id,client_id,plan_version_id,start_date,end_date,status) VALUES (?,?,?,CURRENT_DATE-1,CURRENT_DATE+20,'VIGENTE')",membership,client,version);
        jdbc.update("INSERT INTO membership_periods(id,membership_id,plan_version_id,start_date,end_date) VALUES (?,?,?,CURRENT_DATE-1,CURRENT_DATE+20)",period,membership,version);
        jdbc.update("INSERT INTO payment_records(id,membership_id,period_id,amount_pen,currency,payment_method,payment_timestamp_utc) VALUES (?,?,?,100,'PEN','EFECTIVO',CURRENT_TIMESTAMP)",UUID.randomUUID(),membership,period);
    }
    @AfterEach void cleanup(){
        jdbc.update("DELETE FROM notification_outbox WHERE inbox_item_id IN (SELECT id::text FROM membership_transfers WHERE client_id=?)",client);
        jdbc.update("DELETE FROM audit_events WHERE actor_email IN (?,?)",email(),managerEmail());
        jdbc.update("DELETE FROM membership_transfers WHERE client_id=?",client);
        jdbc.update("DELETE FROM payment_records WHERE membership_id=?",membership);
        jdbc.update("DELETE FROM membership_periods WHERE membership_id=?",membership);
        jdbc.update("DELETE FROM memberships WHERE client_id=?",client);
        jdbc.update("DELETE FROM plan_versions WHERE plan_id=?",plan);
        jdbc.update("DELETE FROM plans WHERE id=?",plan);
        jdbc.update("DELETE FROM clients WHERE id=?",client);
        jdbc.update("DELETE FROM account_roles WHERE account_id IN (?,?)",account,manager);
        jdbc.update("DELETE FROM accounts WHERE id IN (?,?)",account,manager);
        jdbc.update("DELETE FROM branches WHERE organization_id=?",org);
        jdbc.update("DELETE FROM organizations WHERE id=?",org);
    }
    List<Object> race(Supplier<?> first,Supplier<?> second)throws Exception{
        var executor=Executors.newFixedThreadPool(2);var ready=new CountDownLatch(2);var start=new CountDownLatch(1);
        try{
            List<Future<Object>> futures=new ArrayList<>();
            for(Supplier<?> work:List.of(first,second))futures.add(executor.submit(()->{ready.countDown();start.await();try{return work.get();}catch(ConflictException expected){return expected;}}));
            assertTrue(ready.await(10,TimeUnit.SECONDS));start.countDown();
            return List.of(futures.get(0).get(60,TimeUnit.SECONDS),futures.get(1).get(60,TimeUnit.SECONDS));
        }finally{start.countDown();executor.shutdownNow();assertTrue(executor.awaitTermination(10,TimeUnit.SECONDS));}
    }
    @Test void concurrentSameRequestReturnsOnePendingTransfer()throws Exception{
        var request=new Create(UUID.randomUUID(),membership,destination,"Cambio solicitado");
        var results=race(()->service.submit(email(),request),()->service.submit(email(),request));
        assertEquals(((Transfer)results.getFirst()).id(),((Transfer)results.getLast()).id());
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM membership_transfers WHERE client_id=?",Integer.class,client));
        assertEquals(origin,jdbc.queryForObject("SELECT branch_id FROM clients WHERE id=?",UUID.class,client));
    }
    @Test void concurrentPolicyRevisionHasOneWinner()throws Exception{
        var change=new PolicyChange(false,0,"Suspender traslados");
        var results=race(()->service.setPolicy(managerEmail(),org,plan,change),()->service.setPolicy(managerEmail(),org,plan,change));
        assertEquals(1,results.stream().filter(Policy.class::isInstance).count());
        assertEquals(1,results.stream().filter(ConflictException.class::isInstance).count());
        assertEquals(new Policy(false,1),service.policy(managerEmail(),org,plan));
    }
    @Test void approvalAndCancellationSerializeWithoutChangingTerminalStateTwice()throws Exception{
        var created=service.submit(email(),new Create(UUID.randomUUID(),membership,destination,"Cambio solicitado"));
        var results=race(()->service.decide(managerEmail(),org,null,created.id(),new Decision("APROBADA","Verificado")),()->service.cancel(email(),created.id()));
        assertEquals(1,results.stream().filter(Transfer.class::isInstance).count());
        assertEquals(1,results.stream().filter(ConflictException.class::isInstance).count());
        var saved=service.ownHistory(email()).getFirst();
        assertTrue(Set.of("APROBADA","CANCELADA").contains(saved.status()));
        assertEquals(saved.status().equals("APROBADA")?destination:origin,jdbc.queryForObject("SELECT branch_id FROM clients WHERE id=?",UUID.class,client));
    }
}
