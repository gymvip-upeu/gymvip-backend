package com.gymvip.repository;

import com.gymvip.entity.Account;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.List;
import java.util.UUID;

@Repository
public interface AccountRepository extends JpaRepository<Account, UUID> {

    Optional<Account> findByEmailIgnoreCase(String email);

    /** Serialize recovery-code consumption only during the short MFA verification transaction. */
    @Query(value = "SELECT a.* FROM accounts a WHERE a.id = :id FOR UPDATE", nativeQuery = true)
    Optional<Account> findByIdForMfaVerification(@Param("id") UUID id);

    @Query(value="""
            SELECT DISTINCT c.branch_id FROM clients c JOIN accounts a ON a.id=c.account_id
            JOIN branches b ON b.id=c.branch_id AND b.status='ACTIVO'
            WHERE a.id=:accountId AND LOWER(a.email)=LOWER(:email) AND a.status='ACTIVO' AND c.status='ACTIVO'
            AND EXISTS(SELECT 1 FROM account_roles r WHERE r.account_id=a.id AND r.role_id='CLIENTE')
            AND NOT EXISTS(SELECT 1 FROM account_roles r WHERE r.account_id=a.id AND r.role_id<>'CLIENTE')
            """,nativeQuery=true)
    List<UUID> findActiveRegisteredMemberBranches(@Param("accountId") UUID accountId,@Param("email") String email);

    @Query("SELECT a FROM Account a WHERE a.id IN (SELECT c.accountId FROM Client c WHERE c.emailVerified = true AND lower(c.email) = lower(:email))")
    List<Account> findByVerifiedMemberEmail(@Param("email") String email);

    @Query("SELECT a FROM Account a WHERE lower(a.email) = lower(:identifier) " +
           "OR a.id IN (SELECT c.accountId FROM Client c WHERE (c.emailVerified = true AND lower(c.email) = lower(:identifier)) OR upper(c.memberCode) = upper(:identifier)) " +
           "OR a.id IN (SELECT d.client.accountId FROM Document d WHERE d.documentType = 'DNI' AND d.documentNumber = :identifier)")
    Optional<Account> findByIdentifierIgnoreCase(@Param("identifier") String identifier);

    @Query(value = """
            SELECT a.* FROM accounts a JOIN member_identities mi ON mi.account_id=a.id
            WHERE mi.declared_dni=:dni AND a.status='ACTIVO' AND a.directory_only
              AND mi.email_verified_at IS NOT NULL AND mi.whatsapp_verified_at IS NOT NULL
              AND EXISTS(SELECT 1 FROM account_roles r WHERE r.account_id=a.id AND r.role_id='CLIENTE')
              AND NOT EXISTS(SELECT 1 FROM account_roles r WHERE r.account_id=a.id AND r.role_id<>'CLIENTE')
            ORDER BY a.id LIMIT 2
            """,nativeQuery=true)
    List<Account> findVerifiedDirectoryAccountsByDni(@Param("dni") String dni);

    @org.springframework.data.jpa.repository.Modifying
    @Query(value = """
            UPDATE accounts SET first_access_original_hash=password_hash, password_hash=:retiredHash,
                first_access_password_consumed_at=NOW()
            WHERE id=:id AND password_hash=:originalHash AND status='ACTIVO'
              AND first_access_password AND must_change_password
              AND first_access_password_consumed_at IS NULL
              AND temporary_password_expires_at > (NOW() AT TIME ZONE 'UTC')
            """, nativeQuery = true)
    int consumeFirstAccessPassword(@Param("id") UUID id, @Param("originalHash") String originalHash,
                                   @Param("retiredHash") String retiredHash);

    boolean existsByEmailIgnoreCase(String email);

    // A legacy null organization is resolved solely through its persisted, active primary branch.
    String STAFF_COMPANY = """
            FROM accounts a LEFT JOIN branches b ON b.id=a.primary_branch_id
            WHERE (a.organization_id=:organizationId AND (a.primary_branch_id IS NULL OR b.organization_id=:organizationId)
                OR a.organization_id IS NULL AND b.organization_id=:organizationId AND b.status='ACTIVO')
            """;
    @Query(value="SELECT a.* " + STAFF_COMPANY + """
            AND (CAST(:branchId AS uuid) IS NULL OR a.primary_branch_id=:branchId)
            AND EXISTS (SELECT 1 FROM account_roles ar WHERE ar.account_id=a.id AND ar.role_id<>'CLIENTE')
            ORDER BY a.email,a.id
            """, nativeQuery=true)
    List<Account> findScopedStaff(@Param("organizationId") UUID organizationId,@Param("branchId") UUID branchId);

    @Query(value="SELECT EXISTS(SELECT 1 FROM organizations WHERE id=:id AND status='ACTIVO')",nativeQuery=true)
    boolean existsActiveOrganization(@Param("id") UUID id);

    @Query(value="SELECT EXISTS(SELECT 1 FROM branches WHERE id=:branch AND organization_id=:organization AND status='ACTIVO')",nativeQuery=true)
    boolean existsActiveBranchInOrganization(@Param("branch") UUID branch,@Param("organization") UUID organization);

    @Query(value = "SELECT 1 FROM pg_advisory_xact_lock(535872169317)", nativeQuery = true)
    int lockStaffRoleChanges();

    @Query(value="SELECT COUNT(*) " + STAFF_COMPANY + """
            AND a.status='ACTIVO' AND EXISTS(SELECT 1 FROM account_roles r WHERE r.account_id=a.id
                    AND r.role_id IN ('ADMIN','ADMIN_EMPRESA'))
            """, nativeQuery=true)
    long countActiveCompanyAdmins(@Param("organizationId") UUID organizationId);

    @Query("SELECT COUNT(DISTINCT a.id) FROM Account a JOIN a.roles r WHERE r IN ('ADMIN', 'SUPER_ADMIN') AND UPPER(a.status) = 'ACTIVO'")
    long countActiveAdmins();

    @Query("SELECT COUNT(DISTINCT a.id) FROM Account a JOIN a.roles r WHERE r = 'SUPER_ADMIN' AND UPPER(a.status) = 'ACTIVO'")
    long countActiveSuperAdmins();
}
