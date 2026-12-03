package com.gymvip.repository;

import com.gymvip.dto.BranchManager.Candidate;
import com.gymvip.security.StaffAccessPolicy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.util.List;
import java.util.UUID;

@Repository
public class BranchManagerRepository {
    private final JdbcTemplate jdbc;
    public BranchManagerRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    public record Current(UUID manager,long revision) {}

    public Current branch(UUID company,UUID branch,boolean lock) {
        var active=jdbc.queryForList("""
                SELECT b.id FROM branches b JOIN organizations o ON o.id=b.organization_id
                WHERE b.id=? AND b.organization_id=? AND b.status='ACTIVO' AND o.status='ACTIVO'
                """+(lock?" FOR UPDATE OF b FOR SHARE OF o":""),UUID.class,branch,company);
        if(active.isEmpty()) throw StaffAccessPolicy.denied();
        // A new READ COMMITTED statement sees the last committed revision after a concurrent writer releases the branch.
        return jdbc.query("""
                SELECT manager_account_id,revision FROM branch_manager_history
                WHERE branch_id=? ORDER BY revision DESC LIMIT 1
                """,(rs,n)->new Current(rs.getObject(1,UUID.class),rs.getLong(2)),branch)
                .stream().findFirst().orElse(new Current(null,0));
    }

    public List<Candidate> candidates(UUID company,UUID branch) {
        return jdbc.query("""
                SELECT a.id,COALESCE(NULLIF(BTRIM(CONCAT_WS(' ',NULLIF(BTRIM(a.first_name),''),NULLIF(BTRIM(a.last_name),''))),''),a.email),a.email
                FROM accounts a LEFT JOIN branches primary_site ON primary_site.id=a.primary_branch_id
                WHERE a.status='ACTIVO' AND NOT a.must_change_password
                  AND ((a.organization_id=? AND (a.primary_branch_id IS NULL OR primary_site.organization_id=?))
                      OR (a.organization_id IS NULL AND primary_site.organization_id=? AND primary_site.status='ACTIVO'))
                  AND EXISTS(SELECT 1 FROM account_roles roles WHERE roles.account_id=a.id AND roles.role_id='GERENTE_SEDE')
                  AND NOT EXISTS(SELECT 1 FROM account_roles roles WHERE roles.account_id=a.id
                      AND roles.role_id IN ('SUPER_ADMIN','SOPORTE_PLATAFORMA'))
                  AND (a.primary_branch_id=? OR EXISTS(SELECT 1 FROM account_branch_assignments x WHERE x.account_id=a.id
                      AND x.organization_id=? AND x.branch_id=? AND x.status='ACTIVO' AND x.branch_role='GERENTE_SEDE'))
                ORDER BY 2,3,1
                """,(rs,n)->new Candidate(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3)),company,company,company,branch,company,branch);
    }

    public void record(UUID company,UUID branch,UUID previous,UUID next,long revision,UUID actor) {
        jdbc.update("""
                INSERT INTO branch_manager_history(branch_id,revision,organization_id,previous_manager_account_id,manager_account_id,assigned_by)
                VALUES (?,?,?,?,?,?)
                """,branch,revision,company,previous,next,actor);
    }
}
