package com.gymvip.repository;

import com.gymvip.exception.ResourceNotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.util.UUID;

@Repository
public class ImportCompanyLinkRepository {
    private final JdbcTemplate jdbc;
    public ImportCompanyLinkRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record Stage(String ruc,String email,UUID request,boolean busy,boolean linkRequired) {
        @Override public String toString() { return "Stage[company import]"; }
    }

    public Stage read(UUID batch,String company,boolean lock) {
        var rows=jdbc.query("""
                SELECT s.tax_id,s.contact_email,s.company_request_id,
                       b.active_attempt IS NOT NULL AND b.claim_expires_at>clock_timestamp(),s.link_required
                FROM data_import_batches b JOIN data_import_company_staging s ON s.batch_id=b.id
                WHERE b.id=? AND s.company_code=? AND b.import_scope='GLOBAL_MULTIEMPRESA'
                  AND b.organization_id IS NULL AND b.branch_id IS NULL
                """+(lock?" FOR UPDATE OF b,s":""),(rs,n)->new Stage(rs.getString(1),rs.getString(2),rs.getObject(3,UUID.class),rs.getBoolean(4),rs.getBoolean(5)),batch,company);
        if(rows.size()!=1) throw new ResourceNotFoundException("No se encontró una declaración empresarial única en ese lote.");
        return rows.getFirst();
    }

    public void link(UUID batch,String company,UUID request,UUID actor) {
        int updated=jdbc.update("""
                UPDATE data_import_company_staging SET company_request_id=?,linked_by=?,linked_at=NOW()
                WHERE batch_id=? AND company_code=? AND company_request_id IS NULL
                """,request,actor,batch,company);
        if (updated!=1) throw new IllegalStateException("No se pudo confirmar el vínculo empresarial.");
    }
}
