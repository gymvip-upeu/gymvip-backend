package com.gymvip.performance;

import com.gymvip.exception.ConflictException;
import com.gymvip.service.CoverageService;
import com.gymvip.service.MembershipAccessService;
import com.gymvip.service.CorporateMembershipService;
import com.gymvip.support.IsolatedPostgresTestConfiguration;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/** Two independent requests must be observed waiting in PostgreSQL, never inferred from a sleep. */
@SpringBootTest(properties = {"spring.config.import=", "spring.datasource.hikari.maximum-pool-size=4", "comms.push.enabled=false"})
@Import(IsolatedPostgresTestConfiguration.class)
class MembershipModalityConcurrencyIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired MembershipAccessService access;
    @Autowired CoverageService coverage;
    @Autowired CorporateMembershipService corporates;
    @Autowired PlatformTransactionManager transactions;
    @Autowired DataSource dataSource;
    @Autowired Clock clock;
    final UUID company = UUID.randomUUID(), branch = UUID.randomUUID(), actor = UUID.randomUUID();
    final List<UUID> members = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    final UUID family = UUID.randomUUID(), sessions = UUID.randomUUID(), corporate = UUID.randomUUID();
    final List<UUID> plans = new ArrayList<>(), versions = new ArrayList<>(), memberships = new ArrayList<>();
    final String email = actor + "@example.test";
    LocalDate today;
    ExecutorService workers;

    TransactionTemplate transaction() {
        var tx = new TransactionTemplate(transactions);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.setTimeout(60);
        return tx;
    }

    @BeforeEach void committedFixture() throws Exception {
        assertTrue(AopUtils.isAopProxy(access));
        assertTrue(AopUtils.isAopProxy(coverage));
        assertEquals(4, dataSource.unwrap(HikariDataSource.class).getMaximumPoolSize());
        today = LocalDate.now(clock.withZone(ZoneId.of("America/Lima")));
        transaction().executeWithoutResult(status -> {
            jdbc.update("INSERT INTO organizations(id,code,name,is_published) VALUES (?,?,'Modality race QA',false)", company, company.toString());
            jdbc.update("INSERT INTO branches(id,organization_id,code,name,status,is_published) VALUES (?,?,?,'Modality race QA','ACTIVO',false)", branch, company, branch.toString());
            jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id,status,must_change_password,directory_only) VALUES (?,?,'unused-synthetic',?,?,'ACTIVO',false,false)", actor, email, company, branch);
            jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,'ADMIN_EMPRESA')", actor);
            for (UUID member : members) jdbc.update("INSERT INTO clients(id,first_name,last_name,birth_date,member_code,branch_id,status) VALUES (?,'Socio','Race QA',DATE '1990-01-01',?,?,'ACTIVO')", member, "QR-" + member.toString().substring(0, 8), branch);
            paidPeriod(family, members.get(0), "FAMILY", 2, null);
            paidPeriod(sessions, members.get(3), "SESSIONS", 1, 1);
            paidPeriod(corporate, members.get(4), "CORPORATE", 1, null);
            corporates.create(corporateActor(),company,branch,members.get(4),corporate,UUID.randomUUID(),"20138122256","Patrocinador sintético QA");
        });
    }

    @Test void twoBeneficiariesCannotTakeTheSameLastFamilyPlace() throws Exception {
        var auth = new UsernamePasswordAuthenticationToken(email, "unused", List.of());
        var results = race(members.get(0), List.of(
                () -> { access.assignFamily(auth, company, branch, members.get(0), family, members.get(1), "PAREJA", true, 0); return "SAVED"; },
                () -> { access.assignFamily(auth, company, branch, members.get(0), family, members.get(2), "OTRO", true, 0); return "SAVED"; }));
        assertEquals(1, Collections.frequency(results, "SAVED"));
        assertEquals(1, Collections.frequency(results, "CONFLICT"));
        assertEquals(1, count("SELECT count(*) FROM membership_family_members WHERE period_id=?", family));
        assertEquals(1, count("SELECT family_revision::integer FROM membership_periods WHERE id=?", family));
        assertEquals(1, count("SELECT count(*) FROM audit_events WHERE actor_email=? AND action='ASSIGN_FAMILY_MEMBER'", email));
        assertEquals(1, count("SELECT count(*) FROM payment_records WHERE period_id=?", family));
    }

    @Test void competingAttendanceDaysCannotConsumeTheSameLastSession() throws Exception {
        UUID member = members.get(3);
        var results = race(member, List.of(
                () -> consume(member, UUID.randomUUID(), today),
                () -> consume(member, UUID.randomUUID(), today.plusDays(1))));
        assertEquals(1, Collections.frequency(results, "SAVED"));
        assertEquals(1, Collections.frequency(results, "CONFLICT"));
        assertSessionUsedOnce(member);
        assertEquals(1, count("SELECT count(*) FROM member_attendance WHERE client_id=?", member), "Rejected attendance transaction must roll back");
    }

    @Test void twoEmployeesCannotTakeTheSameCorporateContractPlace() throws Exception {
        var results=race(members.get(4),List.of(
            ()->{corporates.nominate(corporateActor(),company,branch,members.get(4),corporate,members.get(5),true,1);return "SAVED";},
            ()->{corporates.nominate(corporateActor(),company,branch,members.get(4),corporate,members.get(6),true,1);return "SAVED";}));
        assertEquals(1,Collections.frequency(results,"SAVED"));assertEquals(1,Collections.frequency(results,"CONFLICT"));
        assertEquals(1,count("SELECT count(*) FROM membership_corporate_beneficiaries WHERE period_id=?",corporate));
        assertEquals(2,count("SELECT revision::integer FROM membership_corporate_contracts WHERE membership_id=(SELECT membership_id FROM membership_periods WHERE id=?)",corporate));
        assertEquals(1,count("SELECT count(*) FROM audit_events WHERE actor_email=? AND action='NOMINATE_CORPORATE_MEMBER'",email));
        assertEquals(1,count("SELECT count(*) FROM payment_records WHERE period_id=?",corporate));
    }
    UsernamePasswordAuthenticationToken corporateActor(){
        return new UsernamePasswordAuthenticationToken(email,"unused",List.of(
            new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN_EMPRESA"),
            new org.springframework.security.core.authority.SimpleGrantedAuthority("memberships.create"),
            new org.springframework.security.core.authority.SimpleGrantedAuthority("memberships.read")));
    }

    @Test void concurrentRetryOfOneAttendanceKeepsOneLedgerEntry() throws Exception {
        UUID member = members.get(3), attendance = UUID.randomUUID();
        transaction().executeWithoutResult(status -> attendance(member, attendance, today));
        var retry = (Callable<String>) () -> {
            coverage.lockAttendanceClient(member);
            coverage.consumeAttendance(member, attendance, today);
            return "SAVED";
        };
        assertEquals(List.of("SAVED", "SAVED"), race(member, List.of(retry, retry)));
        assertSessionUsedOnce(member);
        assertEquals(1, count("SELECT count(*) FROM member_attendance WHERE client_id=?", member));
    }

    String consume(UUID member, UUID attendance, LocalDate day) {
        coverage.lockAttendanceClient(member);
        attendance(member, attendance, day);
        coverage.consumeAttendance(member, attendance, day);
        return "SAVED";
    }
    void assertSessionUsedOnce(UUID member) {
        assertEquals(1, count("SELECT used_sessions FROM membership_session_balances WHERE period_id=?", sessions));
        assertEquals(1, count("SELECT count(*) FROM membership_session_usage WHERE period_id=? AND client_id=?", sessions, member));
        assertFalse(coverage.verify(member).allowed());
    }

    List<String> race(UUID lockedClient, List<Callable<String>> operations) throws Exception {
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var tag = "modality-qa-" + UUID.randomUUID();
        workers = Executors.newFixedThreadPool(3);
        var futures = new ArrayList<Future<String>>();
        Future<?> blocker = workers.submit(() -> transaction().executeWithoutResult(status -> {
            coverage.lockAttendanceClient(lockedClient);
            locked.countDown();
            try { assertTrue(release.await(30, TimeUnit.SECONDS), "Harness lock release timed out"); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted); }
        }));
        try {
            assertTrue(locked.await(20, TimeUnit.SECONDS), "Fixture lock not acquired");
            for (Callable<String> operation : operations) futures.add(workers.submit(() -> {
                try {
                    return transaction().execute(status -> {
                        assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                        assertEquals(Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED), TransactionSynchronizationManager.getCurrentTransactionIsolationLevel());
                        jdbc.queryForObject("SELECT set_config('application_name',?,true)", String.class, tag);
                        try { return operation.call(); }
                        catch (RuntimeException failure) { throw failure; }
                        catch (Exception failure) { throw new IllegalStateException(failure); }
                    });
                } catch (ConflictException expected) { return "CONFLICT"; }
            }));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            int waiting;
            do {
                waiting = count("SELECT count(DISTINCT pid) FROM pg_stat_activity WHERE application_name=? AND cardinality(pg_blocking_pids(pid))>0", tag);
                if (waiting == 2) break;
                Thread.sleep(20); // Sampling cadence only: the assertion depends on PostgreSQL lock state.
            } while (System.nanoTime() < deadline);
            assertEquals(2, waiting, "Both independent database sessions must wait before release");
            release.countDown();
            blocker.get(30, TimeUnit.SECONDS);
            var results = new ArrayList<String>();
            for (Future<String> future : futures) results.add(future.get(60, TimeUnit.SECONDS));
            return results;
        } finally {
            release.countDown();
            futures.forEach(future -> future.cancel(true));
            blocker.cancel(true);
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(70, TimeUnit.SECONDS), "Workers must stop before cleanup");
        }
    }

    void paidPeriod(UUID period, UUID member, String mode, int max, Integer quota) {
        UUID plan = UUID.randomUUID(), version = UUID.randomUUID(), membership = UUID.randomUUID();
        plans.add(plan); versions.add(version); memberships.add(membership);
        String name = "Race QA " + plan;
        jdbc.update("INSERT INTO plans(id,organization_id,name,duration_days,price_pen,access_mode,max_members,included_sessions) VALUES (?,?,?,30,100,?,?,?)", plan, company, name, mode, max, quota);
        jdbc.update("INSERT INTO plan_versions(id,plan_id,version_number,name,duration_days,price_pen,access_mode,max_members,included_sessions) VALUES (?,?,1,?,30,100,?,?,?)", version, plan, name, mode, max, quota);
        jdbc.update("INSERT INTO memberships(id,client_id,plan_version_id,start_date,end_date,status) VALUES (?,?,?,?,?,'VIGENTE')", membership, member, version, today, today.plusDays(30));
        jdbc.update("INSERT INTO membership_periods(id,membership_id,plan_version_id,start_date,end_date,created_at,policy_text) VALUES (?,?,?,?,?,?,?)", period, membership, version, today, today.plusDays(30), LocalDateTime.now(clock), "Synthetic concurrency QA");
        jdbc.update("INSERT INTO payment_records(id,membership_id,period_id,amount_pen,currency,payment_method,registered_by_account_id,payment_timestamp_utc) VALUES (?,?,?,100,'PEN','EFECTIVO',?,?)", UUID.randomUUID(), membership, period, actor, LocalDateTime.now(clock));
    }
    void attendance(UUID member, UUID attendance, LocalDate day) {
        jdbc.update("INSERT INTO member_attendance(id,client_id,attendance_date,checked_at_utc,recorded_by) VALUES (?,?,?,?,?)", attendance, member, day, LocalDateTime.now(clock), email);
    }
    int count(String sql, Object... args) { return jdbc.queryForObject(sql, Integer.class, args); }

    @AfterEach void removeOnlyOwnedFixture() throws InterruptedException {
        if (workers != null) {
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(70, TimeUnit.SECONDS));
        }
        transaction().executeWithoutResult(status -> {
            jdbc.update("DELETE FROM audit_events WHERE actor_email=?", email);
            jdbc.update("DELETE FROM membership_family_members WHERE period_id=?", family);
            jdbc.update("DELETE FROM membership_session_usage WHERE period_id=?", sessions);
            jdbc.update("DELETE FROM membership_corporate_beneficiaries WHERE period_id=?",corporate);
            for (UUID member : members) jdbc.update("DELETE FROM member_attendance WHERE client_id=?", member);
            for (UUID period : List.of(family, sessions, corporate)) {
                jdbc.update("DELETE FROM payment_records WHERE period_id=?", period);
                jdbc.update("DELETE FROM membership_session_balances WHERE period_id=?", period);
                jdbc.update("DELETE FROM membership_periods WHERE id=?", period);
            }
            jdbc.update("DELETE FROM membership_corporate_contracts WHERE created_by=?",actor);
            for (UUID id : memberships) jdbc.update("DELETE FROM memberships WHERE id=?", id);
            for (UUID id : versions) jdbc.update("DELETE FROM plan_versions WHERE id=?", id);
            for (UUID id : plans) jdbc.update("DELETE FROM plans WHERE id=?", id);
            for (UUID member : members) jdbc.update("DELETE FROM clients WHERE id=?", member);
            jdbc.update("DELETE FROM account_roles WHERE account_id=?", actor);
            jdbc.update("DELETE FROM accounts WHERE id=?", actor);
            jdbc.update("DELETE FROM branches WHERE id=?", branch);
            jdbc.update("DELETE FROM organizations WHERE id=?", company);
        });
    }
}
