package com.gymvip.repository;

import com.gymvip.dto.MembershipTransfer.*;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.security.StaffAccessPolicy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;

@Repository
public class MembershipTransferRepository {
    private final JdbcTemplate jdbc;
    private final AccountRepository accounts;
    public MembershipTransferRepository(JdbcTemplate jdbc,AccountRepository accounts){this.jdbc=jdbc;this.accounts=accounts;}
    public void lockRoles(){accounts.lockStaffRoleChanges();}
    public record Context(UUID membership,UUID client,UUID account,UUID organization,UUID origin,UUID plan,
                          boolean eligible,String reason,String originName,String planName) {
        public Context(UUID membership,UUID client,UUID account,UUID organization,UUID origin,UUID plan,boolean eligible,String reason){
            this(membership,client,account,organization,origin,plan,eligible,reason,null,null);
        }
    }
    private static final String SELECT="""
        SELECT t.*,CONCAT_WS(' ',c.first_name,c.last_name) AS member_name,b.name AS origin_name,
               d.name AS destination_name,p.name AS plan_name
        FROM membership_transfers t JOIN clients c ON c.id=t.client_id
        JOIN branches b ON b.id=t.origin_branch_id JOIN branches d ON d.id=t.destination_branch_id
        JOIN plans p ON p.id=t.plan_id
        """;
    private Transfer map(ResultSet r,int n)throws SQLException {
        return new Transfer(r.getObject("id",UUID.class),r.getObject("request_id",UUID.class),r.getObject("membership_id",UUID.class),
            r.getObject("organization_id",UUID.class),r.getObject("origin_branch_id",UUID.class),r.getObject("destination_branch_id",UUID.class),
            r.getString("status"),r.getString("reason"),r.getString("decision_reason"),r.getTimestamp("requested_at").toInstant(),
            r.getTimestamp("decided_at")==null?null:r.getTimestamp("decided_at").toInstant(),r.getString("member_name"),
            r.getString("origin_name"),r.getString("destination_name"),r.getString("plan_name"));
    }
    public void lockAccount(UUID account){jdbc.queryForList("SELECT id FROM accounts WHERE id=? FOR UPDATE",account);}
    public Context ownContext(UUID account,boolean lock){
        if(lock){
            lockAccount(account);
            jdbc.queryForList("SELECT id FROM clients WHERE account_id=? ORDER BY id FOR UPDATE",account);
            jdbc.queryForList("SELECT m.id FROM memberships m JOIN clients c ON c.id=m.client_id WHERE c.account_id=? ORDER BY m.id FOR UPDATE OF m",account);
        }
        var contexts=jdbc.query("""
            SELECT m.id,c.id AS client_id,c.account_id,b.organization_id,c.branch_id,p.id AS plan_id,b.name,p.name AS plan_name,
              CASE
                WHEN c.status<>'ACTIVO' OR a.status<>'ACTIVO' OR a.directory_only OR a.must_change_password
                  OR (SELECT count(*) FROM account_roles roles WHERE roles.account_id=a.id)<>1
                  OR NOT EXISTS(SELECT 1 FROM account_roles roles WHERE roles.account_id=a.id AND roles.role_id='CLIENTE') THEN 'ACCOUNT_UNAVAILABLE'
                WHEN (SELECT count(*) FROM clients owned WHERE owned.account_id=a.id)<>1 THEN 'AMBIGUOUS_ACCOUNT'
                WHEN (a.organization_id IS NOT NULL AND a.organization_id<>b.organization_id)
                  OR (a.primary_branch_id IS NOT NULL AND a.primary_branch_id<>b.id) THEN 'ACCOUNT_SCOPE_MISMATCH'
                WHEN b.status<>'ACTIVO' OR o.status<>'ACTIVO' THEN 'ORIGIN_UNAVAILABLE'
                WHEN m.status<>'VIGENTE' OR active_period.plan_id IS NULL THEN 'MEMBERSHIP_NOT_CURRENT'
                WHEN p.organization_id IS DISTINCT FROM b.organization_id OR p.status<>'ACTIVO' THEN 'PLAN_UNAVAILABLE'
                WHEN EXISTS(SELECT 1 FROM membership_periods cp JOIN plan_versions cv ON cv.id=cp.plan_version_id
                     WHERE cp.membership_id=m.id AND cv.access_mode='CORPORATE' AND cp.cancelled_at_utc IS NULL
                       AND cp.end_date>(CURRENT_TIMESTAMP AT TIME ZONE 'America/Lima')::date
                       AND EXISTS(SELECT 1 FROM payment_records pay WHERE pay.period_id=cp.id AND pay.membership_id=m.id
                         AND pay.currency='PEN' AND pay.amount_pen=cv.price_pen
                         AND COALESCE((SELECT SUM(fr.amount_pen) FROM membership_financial_refunds fr WHERE fr.payment_id=pay.id),0)<pay.amount_pen))
                  THEN 'CORPORATE_CONTRACT_REQUIRES_REVIEW'
                WHEN NOT p.transfer_allowed THEN 'PLAN_POLICY_DISABLED'
                WHEN EXISTS(SELECT 1 FROM memberships other WHERE other.client_id=c.id AND other.service_code<>'GYM'
                     AND other.status<>'CANCELADA' AND other.end_date>(CURRENT_TIMESTAMP AT TIME ZONE 'America/Lima')::date) THEN 'OTHER_MEMBERSHIP_REQUIRES_REVIEW'
                ELSE 'ELIGIBLE' END AS eligibility
            FROM clients c JOIN accounts a ON a.id=c.account_id JOIN branches b ON b.id=c.branch_id JOIN organizations o ON o.id=b.organization_id
            JOIN memberships m ON m.client_id=c.id AND m.service_code='GYM'
            LEFT JOIN LATERAL (
                SELECT pv.plan_id FROM membership_periods mp JOIN plan_versions pv ON pv.id=mp.plan_version_id
                WHERE mp.membership_id=m.id AND mp.cancelled_at_utc IS NULL
                  AND mp.start_date<=(CURRENT_TIMESTAMP AT TIME ZONE 'America/Lima')::date
                  AND mp.end_date>(CURRENT_TIMESTAMP AT TIME ZONE 'America/Lima')::date
                  AND EXISTS(SELECT 1 FROM payment_records pay WHERE pay.period_id=mp.id AND pay.membership_id=m.id
                    AND pay.amount_pen=pv.price_pen AND pay.currency='PEN')
                ORDER BY mp.start_date DESC,mp.id LIMIT 1
            ) active_period ON TRUE
            LEFT JOIN plans p ON p.id=active_period.plan_id
            WHERE a.id=?
            """,(r,n)->new Context(r.getObject(1,UUID.class),r.getObject("client_id",UUID.class),r.getObject("account_id",UUID.class),
                r.getObject("organization_id",UUID.class),r.getObject("branch_id",UUID.class),r.getObject("plan_id",UUID.class),
                "ELIGIBLE".equals(r.getString("eligibility")),r.getString("eligibility"),r.getString("name"),r.getString("plan_name")),account);
        if(contexts.size()!=1)return null;
        Context context=contexts.getFirst();
        if(lock && context.plan()!=null){
            jdbc.queryForList("SELECT id FROM plans WHERE id=? FOR SHARE",context.plan());
            jdbc.queryForList("SELECT id FROM organizations WHERE id=? FOR SHARE",context.organization());
            jdbc.queryForList("SELECT id FROM branches WHERE organization_id=? ORDER BY id FOR SHARE",context.organization());
            return ownContext(account,false); // Fresh statement after locks sees a concurrently changed policy or branch status.
        }
        return context;
    }
    public Context contextForTransfer(UUID id){
        UUID account=jdbc.queryForObject("SELECT requester_account_id FROM membership_transfers WHERE id=?",UUID.class,id);
        return ownContext(account,true);
    }
    public UUID pending(UUID client){return jdbc.queryForList("SELECT id FROM membership_transfers WHERE client_id=? AND status='PENDIENTE'",UUID.class,client).stream().findFirst().orElse(null);}
    public List<Destination> destinations(UUID company,UUID origin){return jdbc.query("SELECT id,name FROM branches WHERE organization_id=? AND id<>? AND status='ACTIVO' ORDER BY name,id",(r,n)->new Destination(r.getObject(1,UUID.class),r.getString(2)),company,origin);}
    public Optional<Transfer> byRequest(UUID account,UUID request){return jdbc.query(SELECT+" WHERE t.requester_account_id=? AND t.request_id=?",this::map,account,request).stream().findFirst();}
    public Transfer get(UUID id){return jdbc.query(SELECT+" WHERE t.id=?",this::map,id).stream().findFirst().orElseThrow(()->new ResourceNotFoundException("Solicitud de traslado no encontrada."));}
    public Transfer lockTransfer(UUID id){
        var owners=jdbc.queryForList("SELECT requester_account_id FROM membership_transfers WHERE id=?",UUID.class,id);
        if(owners.isEmpty())throw new ResourceNotFoundException("Solicitud de traslado no encontrada.");
        // Same lock order as submission/cancellation; competing decisions serialize before reading terminal state.
        lockAccount(owners.getFirst());
        jdbc.queryForList("SELECT id FROM membership_transfers WHERE id=? FOR UPDATE",id);
        return get(id);
    }
    public Transfer lockOwnedTransfer(UUID account,UUID id){
        lockAccount(account);
        if(jdbc.queryForList("SELECT id FROM membership_transfers WHERE id=? AND requester_account_id=? FOR UPDATE",UUID.class,id,account).isEmpty())throw StaffAccessPolicy.denied();
        return get(id);
    }
    public List<Transfer> ownHistory(UUID account){return jdbc.query(SELECT+" WHERE t.requester_account_id=? ORDER BY t.requested_at DESC,t.id LIMIT 200",this::map,account);}
    public List<Transfer> list(UUID company,UUID branch){return jdbc.query(SELECT+" WHERE t.organization_id=? AND (CAST(? AS uuid) IS NULL OR t.origin_branch_id=?) ORDER BY t.requested_at DESC,t.id LIMIT 200",this::map,company,branch,branch);}
    public UUID insert(Context c,Create request,UUID account){
        UUID id=UUID.randomUUID();
        jdbc.update("INSERT INTO membership_transfers(id,request_id,requester_account_id,client_id,membership_id,organization_id,origin_branch_id,destination_branch_id,plan_id,reason) VALUES (?,?,?,?,?,?,?,?,?,?)",
            id,request.requestId(),account,c.client(),c.membership(),c.organization(),c.origin(),request.destinationBranchId(),c.plan(),request.reason().trim());return id;
    }
    public void apply(Context c,UUID destination){
        if(jdbc.update("UPDATE clients SET branch_id=?,version=version+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND account_id=? AND branch_id=?",destination,c.client(),c.account(),c.origin())!=1)throw StaffAccessPolicy.denied();
        jdbc.update("UPDATE accounts SET primary_branch_id=?,organization_id=? WHERE id=?",destination,c.organization(),c.account());
    }
    public void finish(UUID id,String status,String reason,UUID actor){jdbc.update("UPDATE membership_transfers SET status=?,decision_reason=?,decided_by=?,decided_at=CURRENT_TIMESTAMP WHERE id=? AND status='PENDIENTE'",status,reason,actor,id);}
    public Policy policy(UUID plan,UUID company,boolean lock){return jdbc.query("SELECT transfer_allowed,transfer_policy_revision FROM plans WHERE id=? AND organization_id=?"+(lock?" FOR UPDATE":""),(r,n)->new Policy(r.getBoolean(1),r.getLong(2)),plan,company).stream().findFirst().orElseThrow(()->new ResourceNotFoundException("Plan no disponible en esta empresa."));}
    public void policy(UUID plan,boolean allowed){jdbc.update("UPDATE plans SET transfer_allowed=?,transfer_policy_revision=transfer_policy_revision+1,updated_at=CURRENT_TIMESTAMP WHERE id=?",allowed,plan);}
    public void notifyParticipants(UUID id,String state){
        // APP is a durable local notice. No email, WhatsApp or push provider is invoked by this workflow.
        jdbc.update("""
            INSERT INTO notification_outbox(id,idempotency_key,channel,recipient,title,payload,status,inbox_item_id)
            SELECT gen_random_uuid(),'transfer:'||t.id||':'||?||':'||a.id,'APP',a.id::text,'Traslado de membresía',
                'Estado de tu solicitud de traslado: '||?,'AVAILABLE',t.id::text
            FROM membership_transfers t JOIN accounts a ON a.id=t.requester_account_id OR (
                a.status='ACTIVO' AND NOT a.must_change_password
                AND COALESCE(a.organization_id,(SELECT organization_id FROM branches WHERE id=a.primary_branch_id))=t.organization_id
                AND (a.primary_branch_id IS NULL OR EXISTS(SELECT 1 FROM branches b WHERE b.id=a.primary_branch_id AND b.organization_id=t.organization_id AND b.status='ACTIVO'))
                AND EXISTS(SELECT 1 FROM account_roles roles WHERE roles.account_id=a.id
                    AND (roles.role_id IN ('ADMIN_EMPRESA','ADMIN','GERENTE_GENERAL','GERENTE')
                      OR roles.role_id='GERENTE_SEDE' AND a.primary_branch_id IN (t.origin_branch_id,t.destination_branch_id)))
                AND NOT EXISTS(SELECT 1 FROM account_roles roles WHERE roles.account_id=a.id AND roles.role_id IN ('SUPER_ADMIN','SOPORTE_PLATAFORMA'))
                AND (NOT EXISTS(SELECT 1 FROM account_roles roles WHERE roles.account_id=a.id AND roles.role_id='GERENTE_SEDE')
                    OR a.primary_branch_id IN (t.origin_branch_id,t.destination_branch_id)))
            WHERE t.id=? AND a.status='ACTIVO' AND NOT a.must_change_password
                AND NOT EXISTS(SELECT 1 FROM account_roles roles WHERE roles.account_id=a.id AND roles.role_id IN ('SUPER_ADMIN','SOPORTE_PLATAFORMA'))
            ON CONFLICT(idempotency_key) DO NOTHING
            """,state,state,id);
    }
}
