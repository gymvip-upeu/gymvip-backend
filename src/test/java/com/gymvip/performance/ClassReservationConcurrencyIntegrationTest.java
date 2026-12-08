package com.gymvip.performance;

import com.gymvip.service.ClassReservationsService;
import com.gymvip.support.IsolatedPostgresTestConfiguration;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** Real PostgreSQL locks and commits: 25 requests share four connections, not 25 simultaneous DB transactions. */
@SpringBootTest(properties={"spring.config.import=", "spring.datasource.hikari.maximum-pool-size=4", "comms.push.enabled=false"})
@Import(IsolatedPostgresTestConfiguration.class)
class ClassReservationConcurrencyIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired ClassReservationsService classes;
    @Autowired PlatformTransactionManager transactions;
    @Autowired DataSource dataSource;
    @Autowired Clock clock;
    private final UUID organization=UUID.randomUUID(), branch=UUID.randomUUID(), trainer=UUID.randomUUID();
    private final UUID registrar=UUID.randomUUID(), course=UUID.randomUUID(), shift=UUID.randomUUID();
    private final UUID plan=UUID.randomUUID(), version=UUID.randomUUID();
    private final List<Member> members=new ArrayList<>();
    private ExecutorService workers;
    private record Member(UUID account, UUID client, UUID membership, UUID period, UUID payment) {
        String email(){return account+"@example.test";}
    }
    private TransactionTemplate writingTransaction() {
        var transaction=new TransactionTemplate(transactions);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setReadOnly(false);
        transaction.setTimeout(60); // Harness timeout, not a latency SLO.
        return transaction;
    }
    @BeforeEach void committedFixture() throws Exception {
        assertTrue(AopUtils.isAopProxy(classes),"Reservations must use the real Spring transactional service");
        assertEquals(4,dataSource.unwrap(HikariDataSource.class).getMaximumPoolSize());
        for(int i=0;i<25;i++)members.add(new Member(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID()));
        writingTransaction().executeWithoutResult(status->{
            LocalDate day=LocalDate.now(clock.withZone(ZoneId.of("America/Lima"))).plusDays(2);
            LocalDate from=day.minusDays(1),until=from.plusDays(30);
            jdbc.update("INSERT INTO organizations(id,code,name,is_published) VALUES (?,?,'Concurrency QA',false)",organization,organization.toString());
            jdbc.update("INSERT INTO branches(id,organization_id,code,name,status,is_published) VALUES (?,?,?,'Concurrency QA','ACTIVO',false)",branch,organization,branch.toString());
            account(trainer,"ENTRENADOR");account(registrar,"RECEPCION");
            jdbc.update("INSERT INTO staff_shifts(id,account_id,branch_id,shift_date,start_time,end_time) VALUES (?,?,?,?,?,?)",
                    shift,trainer,branch,day,LocalTime.of(9,0),LocalTime.of(12,0));
            jdbc.update("INSERT INTO plans(id,organization_id,name,duration_days,price_pen) VALUES (?,?,?,30,100)",plan,organization,"Concurrency QA "+plan);
            jdbc.update("INSERT INTO plan_versions(id,plan_id,version_number,name,duration_days,price_pen) VALUES (?,?,1,?,30,100)",version,plan,"Concurrency QA "+plan);
            for(Member member:members){
                account(member.account(),"CLIENTE");
                jdbc.update("INSERT INTO clients(id,account_id,first_name,last_name,birth_date,member_code,branch_id,status) VALUES (?,?,'Socio','QA',DATE '1990-01-01',?,?,'ACTIVO')",
                        member.client(),member.account(),"QA-"+member.client().toString().substring(0,8),branch);
                jdbc.update("INSERT INTO memberships(id,client_id,plan_version_id,start_date,end_date,status) VALUES (?,?,?,?,?,'VIGENTE')",member.membership(),member.client(),version,from,until);
                jdbc.update("INSERT INTO membership_periods(id,membership_id,plan_version_id,start_date,end_date,created_at,policy_text) VALUES (?,?,?,?,?,?,?)",
                        member.period(),member.membership(),version,from,until,LocalDateTime.now(clock),"Synthetic concurrency fixture");
                jdbc.update("INSERT INTO payment_records(id,membership_id,period_id,amount_pen,currency,payment_method,registered_by_account_id,payment_timestamp_utc) VALUES (?,?,?,100,'PEN','EFECTIVO',?,?)",
                        member.payment(),member.membership(),member.period(),registrar,LocalDateTime.now(clock));
            }
            jdbc.update("INSERT INTO gym_classes(id,organization_id,branch_id,title,category,trainer_name,trainer_account_id,starts_at,duration_minutes,capacity,status) VALUES (?,?,?,'Concurrency QA','FUERZA','Entrenador QA',?,?,60,5,'PROGRAMADA')",
                    course,organization,branch,trainer,day.atTime(10,0));
        }); // Committed and connection released before any worker starts.
        assertEquals(25,jdbc.queryForObject("SELECT count(*) FROM membership_access_periods WHERE plan_version_id=? AND eligible",Integer.class,version));
    }
    private void account(UUID id,String role){
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id,status,must_change_password,directory_only) VALUES (?,?,?,?,?,'ACTIVO',false,false)",
                id,id+"@example.test","unused-in-this-test",organization,branch);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)",id,role);
    }
    @Test void classReservationHandles25ConcurrentRequestsWithoutOverselling() throws Exception {
        var ready=new CountDownLatch(25);var start=new CountDownLatch(1);
        var active=new AtomicInteger();var peak=new AtomicInteger();
        var futures=new ArrayList<Future<String>>();workers=Executors.newFixedThreadPool(25);
        try {
            for(Member member:members)futures.add(workers.submit(()->{
                ready.countDown();assertTrue(start.await(20,TimeUnit.SECONDS),"Start barrier timed out");
                return writingTransaction().execute(status->{
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    assertFalse(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
                    assertEquals(Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED),TransactionSynchronizationManager.getCurrentTransactionIsolationLevel());
                    jdbc.execute((ConnectionCallback<Void>)connection->{
                        assertEquals("PostgreSQL",connection.getMetaData().getDatabaseProductName());
                        assertEquals(java.sql.Connection.TRANSACTION_READ_COMMITTED,connection.getTransactionIsolation());
                        assertFalse(connection.isReadOnly());return null;
                    });
                    int running=active.incrementAndGet();peak.accumulateAndGet(running,Math::max);
                    try {return String.valueOf(classes.reserve(member.email(),course,UUID.randomUUID()).get("status"));}
                    finally {active.decrementAndGet();}
                });
            }));
            assertTrue(ready.await(20,TimeUnit.SECONDS),"All 25 request workers must reach the barrier");
            start.countDown();
            var results=new ArrayList<String>();
            for(Future<String> future:futures)results.add(future.get(90,TimeUnit.SECONDS));
            assertEquals(25,results.size());assertEquals(5,Collections.frequency(results,"RESERVADA"));
            assertEquals(20,Collections.frequency(results,"LISTA_ESPERA"));
            assertTrue(peak.get()>0&&peak.get()<=4,"The 25 requests share the four-connection pool");
            assertEquals(5,jdbc.queryForObject("SELECT count(*) FROM class_reservations WHERE class_id=? AND status='RESERVADA'",Integer.class,course));
            assertEquals(20,jdbc.queryForObject("SELECT count(*) FROM class_reservations WHERE class_id=? AND status='LISTA_ESPERA'",Integer.class,course));
            assertEquals(25,jdbc.queryForObject("SELECT count(DISTINCT client_id) FROM class_reservations WHERE class_id=?",Integer.class,course));
            assertEquals(25,jdbc.queryForObject("SELECT count(*) FROM class_reservation_requests WHERE class_id=?",Integer.class,course));
            System.out.println("[CONCURRENCY CONTRACT] requests=25, pool=4, capacity=5, reserved=5, waitlisted=20");
        } finally {start.countDown();futures.forEach(future->future.cancel(true));workers.shutdownNow();}
    }
    @AfterEach void removeOnlyOwnedFixture() throws InterruptedException {
        if(workers!=null){workers.shutdownNow();assertTrue(workers.awaitTermination(90,TimeUnit.SECONDS),"Workers must stop before fixture cleanup");}
        writingTransaction().executeWithoutResult(status->{
            jdbc.update("DELETE FROM notification_outbox WHERE idempotency_key IN (SELECT 'class_notice_'||e.id::text FROM class_reservation_events e JOIN class_reservations r ON r.id=e.reservation_id WHERE r.class_id=?)",course);
            jdbc.update("DELETE FROM class_reservation_requests WHERE class_id=?",course);
            jdbc.update("DELETE FROM class_reservation_events WHERE reservation_id IN (SELECT id FROM class_reservations WHERE class_id=?)",course);
            jdbc.update("DELETE FROM class_reservations WHERE class_id=?",course);
            jdbc.update("DELETE FROM gym_classes WHERE id=?",course);
            jdbc.update("DELETE FROM staff_shifts WHERE id=?",shift);
            for(Member member:members){
                jdbc.update("DELETE FROM payment_records WHERE id=?",member.payment());
                jdbc.update("DELETE FROM membership_periods WHERE id=?",member.period());
                jdbc.update("DELETE FROM memberships WHERE id=?",member.membership());
                jdbc.update("DELETE FROM clients WHERE id=?",member.client());
                jdbc.update("DELETE FROM accounts WHERE id=?",member.account());
            }
            jdbc.update("DELETE FROM plan_versions WHERE id=?",version);jdbc.update("DELETE FROM plans WHERE id=?",plan);
            jdbc.update("DELETE FROM accounts WHERE id=?",trainer);jdbc.update("DELETE FROM accounts WHERE id=?",registrar);
            jdbc.update("DELETE FROM branches WHERE id=?",branch);jdbc.update("DELETE FROM organizations WHERE id=?",organization);
        });
    }
}
