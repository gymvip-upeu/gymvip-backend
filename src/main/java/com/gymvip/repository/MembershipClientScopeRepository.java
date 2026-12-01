package com.gymvip.repository;

import com.gymvip.model.MembershipClientScope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

/** Resolves the registered owner without choosing or granting an actor's scope. */
@Repository
public class MembershipClientScopeRepository {
    private final JdbcTemplate jdbc;

    public MembershipClientScopeRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<MembershipClientScope> find(UUID clientId, UUID legacyOrganizationId) {
        return jdbc.queryForList("""
                SELECT COALESCE(a.organization_id,b.organization_id,CAST(? AS uuid)) AS organization_id,
                    COALESCE(c.branch_id,a.primary_branch_id) AS branch_id
                FROM clients c LEFT JOIN accounts a ON a.id=c.account_id
                LEFT JOIN branches b ON b.id=c.branch_id WHERE c.id=?
                """, legacyOrganizationId, clientId).stream().findFirst()
                .map(row -> new MembershipClientScope((UUID) row.get("organization_id"), (UUID) row.get("branch_id")));
    }
}
