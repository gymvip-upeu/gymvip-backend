package com.gymvip.repository;

import com.gymvip.dto.MembershipSaleResponse;
import com.gymvip.exception.ResourceNotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/** PostgreSQL persistence for contracts, immutable periods and receipts. */
@Repository
public class MembershipRepository {
    private final JdbcTemplate jdbc;
    private final com.gymvip.service.MembershipFinancialService financials;
    public MembershipRepository(JdbcTemplate jdbc, com.gymvip.service.MembershipFinancialService financials) {
        this.jdbc = jdbc;
        this.financials = financials;
    }

    public record Contract(UUID id, LocalDate end, String status) {}
    public record PlanSnapshot(UUID id, String name, String benefits, int duration, BigDecimal price, com.gymvip.model.PlanAccessTerms accessTerms) {
        public PlanSnapshot(UUID id, String name, String benefits, int duration, BigDecimal price) {
            this(id,name,benefits,duration,price,com.gymvip.model.PlanAccessTerms.individual());
        }
    }
    public record GroupDiscount(UUID enrollmentId, BigDecimal percentage) {}
    public GroupDiscount groupDiscount(UUID client, UUID plan, boolean lock) {
        return jdbc.query("""
            SELECT ge.id,gp.discount_percent FROM group_enrollments ge
            JOIN group_promotions gp ON gp.id=ge.promotion_id
            JOIN group_enrollment_members gm ON gm.group_enrollment_id=ge.id
            JOIN clients c ON c.account_id=gm.account_id
            JOIN accounts a ON a.id=c.account_id AND a.organization_id=ge.organization_id
            WHERE c.id=? AND (gp.plan_id=? OR gp.plan_id IS NULL)
              AND gp.organization_id=ge.organization_id AND gm.status='ACEPTADO' AND gm.accepted_consent
              AND ge.status='COMPLETA' AND gp.status='ACTIVA'
              AND ge.expires_at_utc>(NOW() AT TIME ZONE 'UTC')
              AND (NOW() AT TIME ZONE 'America/Lima')::date BETWEEN gp.valid_from AND gp.valid_until
              AND (SELECT COUNT(*) FROM group_enrollment_members accepted WHERE accepted.group_enrollment_id=ge.id
                   AND accepted.status='ACEPTADO' AND accepted.accepted_consent)>=gp.min_participants
              AND NOT EXISTS(SELECT 1 FROM group_promotion_redemptions used WHERE used.group_enrollment_id=ge.id AND used.client_id=c.id)
            ORDER BY gp.priority DESC,gp.discount_percent DESC,ge.id LIMIT 1
            """+(lock?" FOR SHARE OF ge,gp":""),(r,n)->new GroupDiscount(r.getObject(1,UUID.class),r.getBigDecimal(2)),client,plan)
                .stream().findFirst().orElse(null);
    }
    public void redeemGroup(UUID enrollment, UUID client, UUID payment) {
        jdbc.update("INSERT INTO group_promotion_redemptions(group_enrollment_id,client_id,payment_id) VALUES (?,?,?)",enrollment,client,payment);
    }
    public record SavedOperation(String hash, String response) {}

    public UUID actor(String email) {
        return jdbc.query("SELECT id FROM accounts WHERE lower(email)=lower(?) AND status='ACTIVO'",
                (rs, n) -> rs.getObject(1, UUID.class), email).stream().findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Trabajador activo no encontrado."));
    }
    public void lockOperation(UUID actor, String key) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {}, actor + ":" + key);
    }
    public Optional<SavedOperation> operation(UUID actor, String key) {
        return jdbc.query("SELECT request_hash,response_json FROM membership_operations WHERE actor_id=? AND operation_key=?",
                (rs, n) -> new SavedOperation(rs.getString(1), rs.getString(2)), actor, key).stream().findFirst();
    }
    public void saveOperation(UUID actor, String key, String hash, String json) {
        jdbc.update("INSERT INTO membership_operations(actor_id,operation_key,request_hash,response_json) VALUES (?,?,?,?)",
                actor, key, hash, json);
    }
    public String clientStatus(UUID client, boolean lock) {
        return jdbc.query("SELECT status FROM clients WHERE id=?" + (lock ? " FOR UPDATE" : ""),
                (rs, n) -> rs.getString(1), client).stream().findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Cliente no encontrado."));
    }
    public Optional<Contract> contract(UUID client) {
        return jdbc.query("SELECT id,end_date,status FROM memberships WHERE client_id=? AND service_code='GYM'",
                (rs, n) -> new Contract(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getString(3)),
                client).stream().findFirst();
    }
    public boolean hasPendingPaymentLink(UUID client) {
        Boolean pending = jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM membership_payment_links
                              WHERE client_id=? AND status IN ('PENDING','REVIEW'))
                """, Boolean.class, client);
        return Boolean.TRUE.equals(pending);
    }
    public PlanSnapshot plan(UUID planId, boolean lock) {
        var plans = jdbc.query("SELECT name,benefits,duration_days,price_pen,status,access_mode,max_members,included_sessions FROM plans WHERE id=?" +
                        (lock ? " FOR SHARE" : ""), (rs, n) -> new Object[]{rs.getString(1), rs.getString(2),
                        rs.getInt(3), rs.getBigDecimal(4), rs.getString(5), new com.gymvip.model.PlanAccessTerms(
                                com.gymvip.model.PlanAccessTerms.Mode.valueOf(rs.getString(6)),rs.getInt(7),rs.getObject(8,Integer.class))}, planId);
        if (plans.isEmpty()) throw new ResourceNotFoundException("Plan no encontrado.");
        var plan = plans.getFirst();
        if (!"ACTIVO".equals(plan[4])) throw new com.gymvip.exception.InvalidPlanException("El plan está inactivo.");
        var snapshot = jdbc.query("SELECT id,name,benefits,duration_days,price_pen,access_mode,max_members,included_sessions FROM plan_versions WHERE plan_id=? ORDER BY version_number DESC LIMIT 1",
                (rs, n) -> new PlanSnapshot(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getBigDecimal(5),
                        new com.gymvip.model.PlanAccessTerms(com.gymvip.model.PlanAccessTerms.Mode.valueOf(rs.getString(6)),rs.getInt(7),rs.getObject(8,Integer.class))),
                planId).stream().findFirst().orElseThrow(() -> new com.gymvip.exception.InvalidPlanException("El plan no tiene versión histórica."));
        if (!Objects.equals(plan[0], snapshot.name()) || !Objects.equals(plan[1], snapshot.benefits()) ||
                (int) plan[2] != snapshot.duration() || ((BigDecimal) plan[3]).compareTo(snapshot.price()) != 0 || !Objects.equals(plan[5],snapshot.accessTerms())) {
            throw new com.gymvip.exception.ConflictException("El plan y su versión histórica no coinciden. Solicite revisión del catálogo.");
        }
        return snapshot;
    }

    public UUID requireAccessEligibility(UUID clientId, PlanSnapshot plan, LocalDate start, LocalDate end, boolean lock) {
        boolean beneficiary = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM membership_access_periods WHERE client_id=? AND beneficiary
                    AND start_date<? AND end_date>?)
                """,Boolean.class,clientId,end,start));
        if (beneficiary) throw new com.gymvip.exception.ConflictException("El socio ya es beneficiario de un período familiar que se solapa. Revisa su cobertura antes de contratar.");
        if (plan.accessTerms().mode()!=com.gymvip.model.PlanAccessTerms.Mode.STUDENT) return null;
        return jdbc.query("""
                SELECT id FROM student_verifications WHERE client_id=? AND revoked_at IS NULL
                  AND valid_from<=? AND valid_until>=?
                """+(lock?" FOR SHARE":""),(r,n)->r.getObject(1,UUID.class),clientId,start,end.minusDays(1)).stream().findFirst()
                .orElseThrow(()->new com.gymvip.exception.ConflictException("Registra una acreditación estudiantil verificada que cubra todo el período antes de cobrar."));
    }

    public boolean canAttendAt(UUID clientId, LocalDate day) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM membership_access_periods WHERE client_id=? AND eligible
                    AND start_date<=? AND end_date>? AND (access_mode<>'SESSIONS' OR remaining_sessions>0))
                """,Boolean.class,clientId,day,day));
    }
    public boolean currentSessionsExhausted(UUID clientId,LocalDate day) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM membership_access_periods WHERE client_id=? AND NOT beneficiary AND access_mode='SESSIONS'
                    AND eligible AND start_date<=? AND end_date>?)
                AND NOT EXISTS(SELECT 1 FROM membership_access_periods WHERE client_id=? AND eligible AND start_date<=? AND end_date>?
                    AND (access_mode<>'SESSIONS' OR remaining_sessions>0))
                """,Boolean.class,clientId,day,day,clientId,day,day));
    }
    public void requirePlanOwnership(UUID clientId, UUID planId) {
        Boolean allowed = jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM plans p JOIN clients c ON c.id=?
                    LEFT JOIN accounts a ON a.id=c.account_id LEFT JOIN branches b ON b.id=c.branch_id
                    WHERE p.id=? AND (
                        p.organization_id=COALESCE(b.organization_id,a.organization_id,CAST(? AS uuid))
                        OR (p.organization_id IS NULL AND EXISTS (
                            SELECT 1 FROM memberships m JOIN plan_versions pv ON pv.id=m.plan_version_id
                            WHERE m.client_id=c.id AND pv.plan_id=p.id AND m.status<>'CANCELADA'))
                    )
                )
                """,Boolean.class,clientId,planId,com.gymvip.security.TenantScopeResolver.DEFAULT_ORG_ID);
        if (!Boolean.TRUE.equals(allowed)) throw new org.springframework.security.access.AccessDeniedException(
                "El plan no pertenece a la empresa del socio. Revisa la atribución del catálogo.");
    }
    public void createContract(UUID id, UUID client, UUID version, LocalDate start, LocalDate end) {
        jdbc.update("INSERT INTO memberships(id,client_id,plan_version_id,start_date,end_date,status) VALUES (?,?,?,?,?,'VIGENTE')",
                id, client, version, start, end);
    }
    public void extendContract(UUID id, LocalDate start, LocalDate end) {
        jdbc.update("UPDATE memberships SET start_date=least(start_date,?),end_date=greatest(end_date,?),status='VIGENTE' WHERE id=?", start, end, id);
    }
    public void addPeriod(UUID id, UUID contract, UUID version, LocalDate start, LocalDate end, LocalDateTime at, String policy) {
        jdbc.update("INSERT INTO membership_periods(id,membership_id,plan_version_id,start_date,end_date,created_at,policy_text) VALUES (?,?,?,?,?,?,?)",
                id, contract, version, start, end, at, policy);
    }
    public void addPayment(MembershipSaleResponse sale, UUID actor) {
        jdbc.update("INSERT INTO payment_records(id,membership_id,period_id,amount_pen,currency,payment_method,external_reference,registered_by_account_id,payment_timestamp_utc) VALUES (?,?,?,?,'PEN',?,?,?,?)",
                sale.paymentId(), sale.membershipId(), sale.periodId(), sale.amountPen(), sale.paymentMethod(), sale.reference(), actor, sale.paidAtUtc());
        financials.record(sale.paymentId());
    }
    public void paymentNotes(UUID payment,String notes) { jdbc.update("UPDATE payment_records SET notes=? WHERE id=?",notes,payment); }
    public List<MembershipSaleResponse> history(UUID client) {
        return jdbc.query("""
                SELECT m.id AS membership_id, p.id AS period_id, r.id AS payment_id, m.client_id,
                       v.id AS plan_version_id, v.name, v.benefits, p.policy_text, p.start_date, p.end_date,
                       r.amount_pen, r.currency, r.payment_method, r.external_reference,
                       a.email, r.payment_timestamp_utc
                FROM memberships m JOIN membership_periods p ON p.membership_id=m.id
                JOIN plan_versions v ON v.id=p.plan_version_id
                JOIN payment_records r ON r.period_id=p.id
                JOIN accounts a ON a.id=r.registered_by_account_id
                WHERE m.client_id=? ORDER BY p.start_date DESC, r.id
                """, (rs, n) -> mapSale(rs), client);
    }
    private MembershipSaleResponse mapSale(ResultSet r) throws SQLException {
        LocalDate end = r.getObject("end_date", LocalDate.class);
        UUID payment = r.getObject("payment_id", UUID.class);
        return new MembershipSaleResponse(r.getObject("membership_id", UUID.class), r.getObject("period_id", UUID.class),
                payment, r.getObject("client_id", UUID.class), r.getObject("plan_version_id", UUID.class),
                r.getString("name"), r.getString("benefits"), r.getString("policy_text"), r.getObject("start_date", LocalDate.class), end.minusDays(1), end,
                r.getBigDecimal("amount_pen"), r.getString("currency"), r.getString("payment_method"), r.getString("external_reference"),
                r.getString("email"), r.getObject("payment_timestamp_utc", LocalDateTime.class), "VIP-" + payment);
    }
}
