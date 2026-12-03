package com.gymvip.repository;

import com.gymvip.dto.DataExportDtos.Member;
import com.gymvip.model.DataImportPolicy.Scope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.util.List;

@Repository
public class DataExportRepository {
    private final JdbcTemplate jdbc;
    private static final String FROM="""
            FROM clients c JOIN branches b ON b.id=c.branch_id JOIN organizations o ON o.id=b.organization_id
            WHERE o.status='ACTIVO' AND b.status='ACTIVO'
              AND (CAST(? AS uuid) IS NULL OR o.id=?) AND (CAST(? AS uuid) IS NULL OR b.id=?)
            """;
    public DataExportRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    public long count(Scope scope) {
        return jdbc.queryForObject("SELECT count(*) "+FROM,Long.class,
                scope.organizationId(),scope.organizationId(),scope.branchId(),scope.branchId());
    }
    public List<Member> members(Scope scope,int limit,int offset) {
        return jdbc.query("""
                SELECT c.member_code,c.first_name,c.last_name,c.status,o.code,o.name,b.code,b.name
                """+FROM+" ORDER BY o.id,b.id,c.member_code,c.id LIMIT ? OFFSET ?",
                (rs,n)->new Member(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),
                        rs.getString(5),rs.getString(6),rs.getString(7),rs.getString(8)),
                scope.organizationId(),scope.organizationId(),scope.branchId(),scope.branchId(),limit,offset);
    }
}
