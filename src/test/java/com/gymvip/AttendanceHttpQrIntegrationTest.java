package com.gymvip;

import com.gymvip.support.IsolatedPostgresTestConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Full HTTP/security/service/SQL path; QR payloads are synthetic, not camera/device tests. */
@SpringBootTest(properties = {"spring.config.import=", "comms.push.enabled=false"})
@AutoConfigureMockMvc
@Import({IsolatedPostgresTestConfiguration.class, AttendanceHttpQrIntegrationTest.TimeFixture.class})
@Transactional
class AttendanceHttpQrIntegrationTest {
    @TestConfiguration(proxyBeanMethods = false)
    static class TimeFixture {
        @Bean @Primary Clock qrFixtureClock() { return Clock.fixed(Instant.parse("2026-12-09T18:00:00Z"), ZoneOffset.UTC); }
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired Clock clock;
    UUID org, branch, member, staff;
    LocalDate day;
    String email;
    @BeforeEach void fixture() {
        org = UUID.randomUUID(); branch = UUID.randomUUID(); staff = UUID.randomUUID();
        day = LocalDate.now(clock.withZone(ZoneId.of("America/Lima")));
        jdbc.update("INSERT INTO organizations(id,code,name,is_published) VALUES (?,?,'HTTP QR QA',false)", org, org.toString());
        jdbc.update("INSERT INTO branches(id,organization_id,code,name,status,is_published) VALUES (?,?,?,'HTTP QR QA','ACTIVO',false)", branch, org, branch.toString());
        account(staff, "ADMIN_EMPRESA"); member = member(); email = member + "@example.test";
    }
    @Test void sessionIsConsumedOnceThroughHttpAndRetryCannotDuplicateAttendance() throws Exception {
        UUID period = period(member, "SESSIONS", 1, 1, true);
        String qr = challenge(branch, clock.instant().plusSeconds(60));
        check(qr, "ATTENDANCE_RECORDED", true);
        check(qr, "ALREADY_REGISTERED", false);
        assertEquals(1, count("SELECT count(*) FROM member_attendance WHERE client_id=?", member));
        assertEquals(1, count("SELECT used_sessions FROM membership_session_balances WHERE period_id=?", period));
        assertEquals(1, count("SELECT count(*) FROM membership_session_usage WHERE period_id=?", period));
    }
    @Test void unpaidPeriodCannotEnterThroughAValidQr() throws Exception {
        period(member, "INDIVIDUAL", 1, null, false);
        check(challenge(branch, clock.instant().plusSeconds(60)), "MEMBERSHIP_NOT_STARTED", false);
        assertEquals(0, count("SELECT count(*) FROM member_attendance WHERE client_id=?", member));
    }
    @Test void exactQrExpirationIsRejectedWithoutCreatingAttendance() throws Exception {
        period(member, "INDIVIDUAL", 1, null, true);
        check(challenge(branch, clock.instant()), "CHALLENGE_EXPIRED", false);
        assertEquals(0, count("SELECT count(*) FROM member_attendance WHERE client_id=?", member));
    }
    @Test void inactiveBranchCannotUseAnOtherwiseValidQr() throws Exception {
        period(member, "INDIVIDUAL", 1, null, true);
        String qr = challenge(branch, clock.instant().plusSeconds(60));
        jdbc.update("UPDATE branches SET status='INACTIVO' WHERE id=?", branch);
        check(qr, "TERMINAL_SCOPE_DENIED", false);
        assertEquals(0, count("SELECT count(*) FROM member_attendance WHERE client_id=?", member));
    }
    @Test void familyAssignmentAndRevocationControlQrThroughRealHttp() throws Exception {
        UUID holder = member(), period = period(holder, "FAMILY", 2, null, true);
        String path = "/api/v1/memberships/clients/" + holder + "/access/periods/" + period + "/beneficiaries";
        mvc.perform(post(path).with(staffIdentity())
                .contentType("application/json").content("""
                {"beneficiaryClientId":"%s","relationship":"OTRO","consentConfirmed":true,"expectedRevision":0}
                """.formatted(member))).andExpect(status().isOk());
        String qr = challenge(branch, clock.instant().plusSeconds(60));
        check(qr, "ATTENDANCE_RECORDED", true);
        mvc.perform(post(path + "/" + member + "/revoke").with(staffIdentity())
                .contentType("application/json").content("{\"expectedRevision\":1}")).andExpect(status().isOk());
        check(qr, "MEMBERSHIP_NOT_STARTED", false);
        assertEquals(1, count("SELECT count(*) FROM member_attendance WHERE client_id=?", member));
    }
    @Test void authenticationAndPayloadValidationCannotCreateAttendance() throws Exception {
        mvc.perform(post("/api/v1/member-app/attendance/check-in").contentType("application/json").content("{\"challenge\":\"qa\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/member-app/attendance/check-in").with(user(email).roles("CLIENTE"))
                .contentType("application/json").content("{\"challenge\":\" \"}")).andExpect(status().isBadRequest());
        assertEquals(0, count("SELECT count(*) FROM member_attendance WHERE client_id=?", member));
    }
    void check(String qr, String expected, boolean recorded) throws Exception {
        mvc.perform(post("/api/v1/member-app/attendance/check-in").with(user(email).roles("CLIENTE"))
                .contentType("application/json").content("{\"challenge\":\"" + qr + "\",\"requestId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value(expected)).andExpect(jsonPath("$.recorded").value(recorded));
    }
    org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.UserRequestPostProcessor staffIdentity() {
        var permissions = new java.util.ArrayList<org.springframework.security.core.authority.SimpleGrantedAuthority>();
        permissions.add(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN_EMPRESA"));
        com.gymvip.security.PermissionCatalog.resolvePermissions(java.util.Set.of("ADMIN_EMPRESA"))
                .forEach(value -> permissions.add(new org.springframework.security.core.authority.SimpleGrantedAuthority(value)));
        return user(staff + "@example.test").authorities(permissions);
    }
    void account(UUID id, String role) {
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id,status,must_change_password,directory_only) VALUES (?,?,'unused-synthetic',?,?,'ACTIVO',false,false)", id, id + "@example.test", org, branch);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)", id, role);
    }
    UUID member() {
        UUID id = UUID.randomUUID(); account(id, "CLIENTE");
        jdbc.update("INSERT INTO clients(id,account_id,first_name,last_name,birth_date,member_code,branch_id,status) VALUES (?,?,'Socio','HTTP QR',DATE '1990-01-01',?,?,'ACTIVO')", id, id, "QH-" + id.toString().substring(0,8), branch);
        return id;
    }
    String challenge(UUID venue, Instant expiration) {
        UUID terminal = UUID.randomUUID(); String token = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO attendance_terminals(id,name,venue_id,status,created_by,created_at_utc,shared_secret) VALUES (?,'Terminal QA',?,'ACTIVA',?,?,?)", terminal, venue, staff.toString(), LocalDateTime.now(clock), "synthetic-not-for-use");
        jdbc.update("INSERT INTO attendance_terminal_challenges(id,terminal_id,challenge_token,issued_at_utc,expires_at_utc,created_by) VALUES (?,?,?,?,?,?)", UUID.randomUUID(), terminal, token, java.sql.Timestamp.from(clock.instant().minusSeconds(30)), java.sql.Timestamp.from(expiration), staff.toString());
        return token;
    }
    UUID period(UUID holder, String mode, int max, Integer quota, boolean paid) {
        UUID plan = UUID.randomUUID(), version = UUID.randomUUID(), contract = UUID.randomUUID(), period = UUID.randomUUID();
        String name = "HTTP QA " + plan;
        jdbc.update("INSERT INTO plans(id,organization_id,name,duration_days,price_pen,access_mode,max_members,included_sessions) VALUES (?,?,?,30,100,?,?,?)", plan, org, name, mode, max, quota);
        jdbc.update("INSERT INTO plan_versions(id,plan_id,version_number,name,duration_days,price_pen,access_mode,max_members,included_sessions) VALUES (?,?,1,?,30,100,?,?,?)", version, plan, name, mode, max, quota);
        jdbc.update("INSERT INTO memberships(id,client_id,plan_version_id,start_date,end_date,status) VALUES (?,?,?,?,?,'VIGENTE')", contract, holder, version, day, day.plusDays(30));
        jdbc.update("INSERT INTO membership_periods(id,membership_id,plan_version_id,start_date,end_date,created_at,policy_text) VALUES (?,?,?,?,?,?,'Synthetic HTTP QR QA')", period, contract, version, day, day.plusDays(30), LocalDateTime.now(clock));
        if (paid) jdbc.update("INSERT INTO payment_records(id,membership_id,period_id,amount_pen,currency,payment_method,registered_by_account_id,payment_timestamp_utc) VALUES (?,?,?,100,'PEN','EFECTIVO',?,?)", UUID.randomUUID(), contract, period, staff, LocalDateTime.now(clock));
        return period;
    }
    int count(String sql, Object... args) { return jdbc.queryForObject(sql, Integer.class, args); }
}
