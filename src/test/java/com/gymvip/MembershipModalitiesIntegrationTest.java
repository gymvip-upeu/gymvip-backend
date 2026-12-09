package com.gymvip;

import com.gymvip.exception.ConflictException;
import com.gymvip.service.CoverageService;
import com.gymvip.service.MembershipAccessService;
import com.gymvip.support.IsolatedPostgresTestConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Real service, tenant resolver, PostgreSQL constraints and coverage; every fixture rolls back. */
@SpringBootTest(properties = {"spring.config.import=", "comms.push.enabled=false"})
@Import(IsolatedPostgresTestConfiguration.class)
@Transactional
class MembershipModalitiesIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired MembershipAccessService access;
    @Autowired CoverageService coverage;
    @Autowired Clock clock;
    UUID company, branch, holder, beneficiary, third, familyPeriod;
    LocalDate today;

    @BeforeEach void fixture() {
        today = LocalDate.now(clock.withZone(ZoneId.of("America/Lima")));
        company = company(); branch = branch(company);
        holder = client(branch); beneficiary = client(branch); third = client(branch);
        familyPeriod = period(holder, "FAMILY", 2, null, true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN_EMPRESA", "GERENTE_GENERAL", "SUPER_ADMIN", "ADMIN", "GERENTE"})
    void companyWideWriterCannotChangeAnInactiveBranch(String role) {
        var auth = actor(role);
        jdbc.update("UPDATE branches SET status='INACTIVO' WHERE id=?", branch);
        assertThrows(AccessDeniedException.class, () -> access.verifyStudent(auth, company, null, holder,
                UUID.randomUUID(), null, "Instituto QA", "evidencia sintética", today, today.plusDays(60)));
        assertEquals(0, count("student_verifications", "client_id", holder));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN_EMPRESA", "ADMIN", "GERENTE"})
    void familyUsesOnePaidContractAndKeepsEachBeneficiaryIdentity(String role) {
        var auth = actor(role);
        var result = access.assignFamily(auth, company, branch, holder, familyPeriod, beneficiary, "PAREJA", true, 0);
        assertEquals(1, result.familyMembers().size());
        assertEquals(beneficiary, result.familyMembers().getFirst().clientId());
        assertTrue(coverage.verify(beneficiary).allowed());
        assertEquals(1, count("payment_records", "period_id", familyPeriod));
        assertEquals(0, count("memberships", "client_id", beneficiary));
        assertEquals(1L, revision());
    }

    @Test void revokedFamilyPlaceCannotBeGivenToAnotherPerson() {
        var auth = actor("ADMIN_EMPRESA");
        access.assignFamily(auth, company, branch, holder, familyPeriod, beneficiary, "PAREJA", true, 0);
        access.revokeFamily(auth, company, branch, holder, familyPeriod, beneficiary, 1);
        assertFalse(coverage.verify(beneficiary).allowed());
        assertThrows(ConflictException.class, () -> access.assignFamily(auth, company, branch, holder,
                familyPeriod, third, "OTRO", true, 2));
        assertEquals(1, count("membership_family_members", "period_id", familyPeriod));
    }

    @Test void originalBeneficiaryMayReactivateButStaleRevisionCannotWrite() {
        var auth = actor("ADMIN_EMPRESA");
        access.assignFamily(auth, company, branch, holder, familyPeriod, beneficiary, "PAREJA", true, 0);
        access.revokeFamily(auth, company, branch, holder, familyPeriod, beneficiary, 1);
        access.assignFamily(auth, company, branch, holder, familyPeriod, beneficiary, "PAREJA", true, 2);
        assertTrue(coverage.verify(beneficiary).allowed());
        assertEquals(3L, revision());
        assertThrows(ConflictException.class, () -> access.revokeFamily(auth, company, branch, holder,
                familyPeriod, beneficiary, 1));
        assertTrue(coverage.verify(beneficiary).allowed());
    }

    @Test void familyCannotAssignAnUnpaidPeriodOrCreatePaymentEvidence() {
        var auth = actor("ADMIN_EMPRESA");
        jdbc.update("DELETE FROM payment_records WHERE period_id=?", familyPeriod);
        assertThrows(ConflictException.class, () -> access.assignFamily(auth, company, branch, holder,
                familyPeriod, beneficiary, "PAREJA", true, 0));
        assertEquals(0, count("membership_family_members", "period_id", familyPeriod));
        assertEquals(0, count("payment_records", "period_id", familyPeriod));
    }

    @Test void beneficiaryMustBelongToTheSameBranchEvenForCompanyWideWriter() {
        var auth = actor("ADMIN_EMPRESA");
        jdbc.update("UPDATE clients SET branch_id=? WHERE id=?", branch(company), beneficiary);
        assertThrows(AccessDeniedException.class, () -> access.assignFamily(auth, company, null, holder,
                familyPeriod, beneficiary, "PAREJA", true, 0));
        assertEquals(0, count("membership_family_members", "period_id", familyPeriod));
    }

    @Test void companyWideReadDoesNotLeakAnotherCompany() {
        var auth = actor("ADMIN_EMPRESA");
        UUID outsider = client(branch(company()));
        assertThrows(AccessDeniedException.class, () -> access.summary(auth, company, null, outsider));
    }

    @Test void studentRequestReplayIsSingleAndRevocationRemovesOnlyStudentCoverage() {
        var auth = actor("ADMIN_EMPRESA");
        UUID request = UUID.randomUUID();
        var verified = access.verifyStudent(auth, company, branch, beneficiary, request, null,
                "Instituto QA", "referencia sintética", today, today.plusDays(60));
        var replay = access.verifyStudent(auth, company, branch, beneficiary, request, null,
                "Instituto QA", "referencia sintética", today, today.plusDays(60));
        assertEquals(verified.student().id(), replay.student().id());
        assertEquals(1, count("student_verifications", "client_id", beneficiary));
        period(beneficiary, "STUDENT", 1, null, true);
        assertTrue(coverage.verify(beneficiary).allowed());
        access.revokeStudent(auth, company, branch, beneficiary, verified.student().id(), "Retiro explícito QA");
        assertFalse(coverage.verify(beneficiary).allowed());
        assertTrue(coverage.verify(holder).allowed());
    }

    @Test void studentReplacementCannotShortenAPaidPeriod() {
        var auth = actor("ADMIN_EMPRESA");
        var verified = access.verifyStudent(auth, company, branch, beneficiary, UUID.randomUUID(), null,
                "Instituto QA", "referencia sintética", today, today.plusDays(60));
        period(beneficiary, "STUDENT", 1, null, true);
        assertThrows(ConflictException.class, () -> access.verifyStudent(auth, company, branch, beneficiary,
                UUID.randomUUID(), verified.student().id(), "Instituto QA", "nueva referencia", today, today.plusDays(2)));
        assertTrue(coverage.verify(beneficiary).allowed());
        assertEquals(verified.student().id(), access.summary(auth, company, branch, beneficiary).student().id());
    }

    @Test void lastSessionIsConsumedOnceAndCancellationPreservesTheLedger() {
        UUID pack = period(beneficiary, "SESSIONS", 1, 1, true);
        assertTrue(coverage.verify(beneficiary).allowed());
        UUID attendance = attendance(beneficiary);
        coverage.lockAttendanceClient(beneficiary);
        coverage.consumeAttendance(beneficiary, attendance, today);
        coverage.consumeAttendance(beneficiary, attendance, today);
        assertEquals(1, jdbc.queryForObject("SELECT used_sessions FROM membership_session_balances WHERE period_id=?", Integer.class, pack));
        assertEquals(1, count("membership_session_usage", "period_id", pack));
        assertFalse(coverage.verify(beneficiary).allowed());
        assertTrue(coverage.recordedSessionStillValid(beneficiary, today));
        jdbc.update("UPDATE membership_periods SET cancelled_at_utc=?,cancellation_reason='Synthetic QA cancellation' WHERE id=?", LocalDateTime.now(clock), pack);
        assertFalse(coverage.recordedSessionStillValid(beneficiary, today));
        assertEquals(1, count("membership_session_usage", "period_id", pack));
        assertTrue(coverage.verify(holder).allowed());
    }

    @Test void unpaidSessionPackCannotProvideCoverageOrConsumeQuota() {
        UUID pack = period(beneficiary, "SESSIONS", 1, 2, false);
        assertFalse(coverage.verify(beneficiary).allowed());
        UUID attendance = attendance(beneficiary);
        coverage.lockAttendanceClient(beneficiary);
        assertThrows(ConflictException.class, () -> coverage.consumeAttendance(beneficiary, attendance, today));
        assertEquals(0, jdbc.queryForObject("SELECT used_sessions FROM membership_session_balances WHERE period_id=?", Integer.class, pack));
        assertEquals(0, count("membership_session_usage", "period_id", pack));
    }

    private UUID attendance(UUID member) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO member_attendance(id,client_id,attendance_date,checked_at_utc,recorded_by) VALUES (?,?,?,?, 'synthetic@example.test')",
                id, member, today, LocalDateTime.now(clock));
        return id;
    }

    private UUID company() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO organizations(id,code,name,is_published) VALUES (?,?,'Modalities QA',false)", id, id.toString());
        return id;
    }
    private UUID branch(UUID organization) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO branches(id,organization_id,code,name,status,is_published) VALUES (?,?,?,'Modalities QA','ACTIVO',false)",
                id, organization, id.toString());
        return id;
    }
    private UUID client(UUID site) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO clients(id,first_name,last_name,birth_date,member_code,branch_id,status) VALUES (?,'Socio','QA',DATE '1990-01-01',?,?,'ACTIVO')",
                id, "QA-" + id.toString().substring(0, 8), site);
        return id;
    }
    private UsernamePasswordAuthenticationToken actor(String role) {
        UUID id = UUID.randomUUID();
        String email = id + "@example.test";
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id,status,must_change_password,directory_only) VALUES (?,?, 'unused-synthetic',?,?,'ACTIVO',false,false)",
                id, email, company, branch);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)", id, role);
        return new UsernamePasswordAuthenticationToken(email, "unused", List.of());
    }
    private UUID period(UUID member, String mode, int maxMembers, Integer sessions, boolean paid) {
        UUID plan = UUID.randomUUID(), version = UUID.randomUUID(), membership = UUID.randomUUID(), period = UUID.randomUUID();
        String name = "QA " + plan;
        jdbc.update("INSERT INTO plans(id,organization_id,name,duration_days,price_pen,access_mode,max_members,included_sessions) VALUES (?,?,?,30,100,?,?,?)",
                plan, company, name, mode, maxMembers, sessions);
        jdbc.update("INSERT INTO plan_versions(id,plan_id,version_number,name,duration_days,price_pen,access_mode,max_members,included_sessions) VALUES (?,?,1,?,30,100,?,?,?)",
                version, plan, name, mode, maxMembers, sessions);
        jdbc.update("INSERT INTO memberships(id,client_id,plan_version_id,start_date,end_date,status) VALUES (?,?,?,?,?,'VIGENTE')",
                membership, member, version, today, today.plusDays(30));
        jdbc.update("INSERT INTO membership_periods(id,membership_id,plan_version_id,start_date,end_date,created_at,policy_text) VALUES (?,?,?,?,?,?,?)",
                period, membership, version, today, today.plusDays(30), LocalDateTime.now(clock), "Synthetic QA");
        if (paid) {
            var registrar = actor("RECEPCION");
            UUID actorId = jdbc.queryForObject("SELECT id FROM accounts WHERE email=?", UUID.class, registrar.getName());
            jdbc.update("INSERT INTO payment_records(id,membership_id,period_id,amount_pen,currency,payment_method,registered_by_account_id,payment_timestamp_utc) VALUES (?,?,?,100,'PEN','EFECTIVO',?,?)",
                    UUID.randomUUID(), membership, period, actorId, LocalDateTime.now(clock));
        }
        return period;
    }
    private int count(String table, String column, UUID id) {
        // Identifiers are constants in this test, never request input.
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE " + column + "=?", Integer.class, id);
    }
    private long revision() {
        return jdbc.queryForObject("SELECT family_revision FROM membership_periods WHERE id=?", Long.class, familyPeriod);
    }
}
