package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.features.members.application.MemberWorkspaceService;
import com.gymvip.repository.AccountRepository;
import com.gymvip.saas.repository.B2CExperienceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
@Transactional
class B2CReviewScopeIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    B2CExperienceRepository reviews;
    UUID organization, branch, sibling, foreignOrganization, foreignBranch, client, account;
    String email;

    @BeforeEach
    void fixture() {
        organization = company(); foreignOrganization = company();
        branch = branch(organization); sibling = branch(organization); foreignBranch = branch(foreignOrganization);
        client = UUID.randomUUID(); account = UUID.randomUUID(); email = account + "@example.test";
        jdbc.update("INSERT INTO accounts(id,email,password_hash) VALUES (?,?,'unused-fixture')", account, email);
        jdbc.update("INSERT INTO clients(id,first_name,last_name,birth_date,member_code,account_id,branch_id) VALUES (?,'Review','Fixture',DATE '1990-01-01',?,?,?)",
                client, "QA-" + client.toString().substring(0, 20), account, branch);
        var accounts = mock(AccountRepository.class);
        when(accounts.findByEmailIgnoreCase(email)).thenReturn(Optional.of(new Account(account, email, "unused", Set.of("CLIENTE"), "ACTIVO", false)));
        var workspace = mock(MemberWorkspaceService.class);
        when(workspace.findOwnClient(email)).thenReturn(Optional.of(client));
        reviews = new B2CExperienceRepository(jdbc, accounts, workspace);
    }

    @Test void membershipInAnotherCompanyDoesNotAuthorizeReview() {
        membership(organization);
        assertThrows(AccessDeniedException.class, () -> review(foreignOrganization, foreignBranch));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM gym_reviews WHERE author_account_id=?", Integer.class, account));
    }

    @Test void membershipInAnotherBranchDoesNotAuthorizeBranchReview() {
        membership(organization);
        assertThrows(AccessDeniedException.class, () -> review(organization, sibling));
    }

    @Test void sameCompanyMembershipAllowsCompanyReviewWithoutBranch() {
        membership(organization);
        assertEquals("ACTIVE_OR_PAST_MEMBERSHIP", review(organization, null).get("verifiedEligibilitySource"));
    }

    @Test void sameBranchMembershipAllowsReview() {
        membership(organization);
        assertEquals("ACTIVE_OR_PAST_MEMBERSHIP", review(organization, branch).get("verifiedEligibilitySource"));
    }

    @Test void attendanceAtAnotherCompanyDoesNotAuthorizeReview() {
        attendance(branch);
        assertThrows(AccessDeniedException.class, () -> review(foreignOrganization, foreignBranch));
    }

    @Test void attendanceAtAnotherBranchDoesNotAuthorizeBranchReview() {
        attendance(branch);
        assertThrows(AccessDeniedException.class, () -> review(organization, sibling));
    }

    @Test void attendanceAtRequestedBranchAllowsReview() {
        attendance(sibling);
        assertEquals("VERIFIED_ATTENDANCE", review(organization, sibling).get("verifiedEligibilitySource"));
    }

    @Test void branchCannotBeAttributedToAnotherCompany() {
        attendance(branch); membership(organization);
        assertThrows(AccessDeniedException.class, () -> review(organization, foreignBranch));
    }

    @Test void unlocatedLegacyAttendanceDoesNotProveVisitToAnyGym() {
        jdbc.update("INSERT INTO member_attendance(id,client_id,attendance_date,checked_at_utc,recorded_by) VALUES (?,?,CURRENT_DATE,CURRENT_TIMESTAMP,'fixture')", UUID.randomUUID(), client);
        assertThrows(AccessDeniedException.class, () -> review(organization, branch));
    }

    private Map<String,Object> review(UUID org, UUID venue) { return reviews.createVerifiedReview(email, org, venue, 4, 4, 4, 4, 4, "Experiencia de prueba verificable"); }
    private UUID company() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO organizations(id,code,name) VALUES (?,?,'Review company')", id, id.toString()); return id;
    }
    private UUID branch(UUID org) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES (?,?,?,'Review branch')", id, org, id.toString()); return id;
    }
    private void membership(UUID org) {
        UUID plan = UUID.randomUUID(), version = UUID.randomUUID();
        jdbc.update("INSERT INTO plans(id,name,duration_days,price_pen,organization_id) VALUES (?,?,30,100,?)", plan, plan.toString(), org);
        jdbc.update("INSERT INTO plan_versions(id,plan_id,version_number,name,duration_days,price_pen) VALUES (?,?,1,?,30,100)", version, plan, plan.toString());
        jdbc.update("INSERT INTO memberships(id,client_id,plan_version_id,start_date,end_date,status) VALUES (?,?,?,CURRENT_DATE-60,CURRENT_DATE-30,'VENCIDA')", UUID.randomUUID(), client, version);
    }
    private void attendance(UUID venue) {
        UUID terminal = UUID.randomUUID();
        jdbc.update("INSERT INTO attendance_terminals(id,name,venue_id,created_by,created_at_utc,shared_secret) VALUES (?,'Review terminal',?,'fixture',CURRENT_TIMESTAMP,'unused-fixture')", terminal, venue);
        jdbc.update("INSERT INTO member_attendance(id,client_id,attendance_date,checked_at_utc,recorded_by,terminal_id) VALUES (?,?,CURRENT_DATE,CURRENT_TIMESTAMP,'fixture',?)", UUID.randomUUID(), client, terminal);
    }
}
