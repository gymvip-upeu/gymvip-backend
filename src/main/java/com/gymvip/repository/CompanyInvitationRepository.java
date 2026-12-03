package com.gymvip.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.util.Optional;
import java.util.UUID;

@Repository
public class CompanyInvitationRepository {
    private final JdbcTemplate jdbc;

    public CompanyInvitationRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record Pending(UUID account, String email, String previous, boolean recent) {}

    public Optional<Pending> pending(UUID request) {
        jdbc.queryForList("SELECT id FROM organization_requests WHERE id=? FOR UPDATE", UUID.class, request);
        return jdbc.query("""
                SELECT a.id,r.contact_email,i.email_status, i.expires_at>NOW()+INTERVAL '23 hours 59 minutes'
                FROM organization_requests r JOIN organizations o ON o.id=r.approved_organization_id
                JOIN accounts a ON a.organization_id=o.id AND LOWER(a.email)=LOWER(r.contact_email)
                LEFT JOIN company_activation_invitations i ON i.request_id=r.id
                WHERE r.id=? AND r.status IN ('APROBADA','INVITACION_ENVIADA') AND a.status='PENDIENTE_ACTIVACION'
                    AND (o.status='PENDIENTE_ACTIVACION' OR (o.status='ACTIVO' AND r.origin='PUBLIC' AND r.contact_authorized_at IS NULL))
                FOR UPDATE OF r,o,a
                """,(rs,n)->new Pending(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getBoolean(4)),request)
                .stream().findFirst();
    }

    public void issue(UUID id, UUID request, UUID account, String hash, String actor, String emailStatus) {
        jdbc.update("""
                INSERT INTO company_activation_invitations(id,request_id,account_id,token_hash,expires_at,sent_by,delivery_mode,email_status)
                VALUES (?,?,?,?,NOW()+INTERVAL '24 hours',?,'LINK',?)
                ON CONFLICT (request_id) DO UPDATE SET id=EXCLUDED.id,token_hash=EXCLUDED.token_hash,
                    account_id=EXCLUDED.account_id,expires_at=EXCLUDED.expires_at,consumed_at=NULL,sent_by=EXCLUDED.sent_by,
                    email_status=EXCLUDED.email_status,provider_id=NULL,delivery_mode='LINK'
                """,id,request,account,hash,actor,emailStatus);
    }

    public record Activation(UUID request, UUID account, UUID organization, String email, boolean consentNeeded) {}

    public Optional<Activation> activation(String hash) {
        var requests = jdbc.queryForList("SELECT request_id FROM company_activation_invitations WHERE token_hash=?", UUID.class,hash);
        if (requests.isEmpty()) return Optional.empty();
        UUID id = requests.getFirst();
        jdbc.queryForObject("SELECT id FROM organization_requests WHERE id=? FOR UPDATE",UUID.class,id);
        return jdbc.query("""
                SELECT r.id,a.id,o.id,a.email,NOT r.legal_accepted
                FROM organization_requests r JOIN company_activation_invitations i ON i.request_id=r.id
                JOIN accounts a ON a.id=i.account_id AND LOWER(a.email)=LOWER(r.contact_email)
                JOIN organizations o ON o.id=r.approved_organization_id AND o.id=a.organization_id
                WHERE r.id=? AND i.token_hash=? AND i.consumed_at IS NULL AND i.expires_at>clock_timestamp()
                  AND i.delivery_mode='LINK' AND a.status='PENDIENTE_ACTIVACION' AND r.status IN ('APROBADA','INVITACION_ENVIADA')
                  AND ((r.contact_authorized_by IS NOT NULL AND o.status='PENDIENTE_ACTIVACION') OR
                       (r.origin='PUBLIC' AND r.contact_authorized_at IS NULL AND o.status='ACTIVO' AND r.legal_accepted))
                FOR UPDATE OF a,o,i
                """,(rs,n)->new Activation(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getObject(3,UUID.class),
                    rs.getString(4),rs.getBoolean(5)),id,hash).stream().findFirst();
    }

    public boolean currentTerms(String version) {
        return !jdbc.queryForList("SELECT id FROM legal_document_versions WHERE document_code='TERMS_OF_SERVICE' AND is_active AND version=? FOR SHARE",
                UUID.class,version).isEmpty();
    }

    public void activate(Activation row, String encoded, String version) {
        if (row.consentNeeded()) jdbc.update("""
                INSERT INTO user_legal_acceptances(id,account_id,subject_email,document_code,document_version,purpose)
                VALUES (?,?,?,'TERMS_OF_SERVICE',?,'COMPANY_ACTIVATION')
                """,UUID.randomUUID(),row.account(),row.email(),version);
        jdbc.update("""
                UPDATE accounts SET password_hash=?,status='ACTIVO',must_change_password=false,
                first_access_password=false,temporary_password_expires_at=NULL WHERE id=?
                """,encoded,row.account());
        jdbc.update("UPDATE organizations SET status='ACTIVO',updated_at=NOW() WHERE id=?",row.organization());
        jdbc.update("UPDATE company_activation_invitations SET consumed_at=NOW() WHERE request_id=?",row.request());
        jdbc.update("""
                UPDATE organization_requests SET status='ACTIVADA',legal_version=CASE WHEN legal_accepted THEN legal_version ELSE ? END,
                    legal_accepted=true,contact_activated_at=NOW(),updated_at_utc=NOW() WHERE id=?
                """, version,row.request());
    }
}
