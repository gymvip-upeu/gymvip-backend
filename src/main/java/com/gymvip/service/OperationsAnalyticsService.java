package com.gymvip.service;

import com.gymvip.security.PermissionCatalog;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

/** Read-only operational indicators; never a bank settlement or tax document. */
@Service
public class OperationsAnalyticsService {
    private static final ZoneId LIMA = ZoneId.of("America/Lima");
    private static final Set<String> READ = Set.of("SUPER_ADMIN", "ADMIN_EMPRESA", "GERENTE_GENERAL", "GERENTE_SEDE", "AUDITOR_EMPRESA", "CONTADOR");
    private final JdbcTemplate jdbc;
    private final TenantScopeResolver tenants;
    private final Clock clock;

    public OperationsAnalyticsService(JdbcTemplate jdbc, TenantScopeResolver tenants, Clock clock) {
        this.jdbc = jdbc;
        this.tenants = tenants;
        this.clock = clock;
    }

    public record Finance(BigDecimal grossPen, BigDecimal returnedPen, BigDecimal balancePen,
                          long reviewedPayments, long unregisteredOrders, long openCashRegisters, long cashClosuresWithVariance) {}
    public record Branch(UUID id, String name, long activeMembers, long attendance, long uniqueVisitors,
                         long expiringMembers, long withoutAttendance14Days, Finance finance, Long quarantinedUnits) {}
    public record HeatCell(int weekday, int hour, long visits) {}
    public record Report(String from, String until, String generatedAt, String timeZone, String attendanceBasis,
                         String financeBasis, String fiscalIssuance, String bankSettlement,
                         List<Branch> branches, List<HeatCell> heatmap) {}

    private static final String SCOPE = """
            WITH scope AS (
              SELECT id,name FROM branches WHERE organization_id=? AND status='ACTIVO' AND (?::uuid IS NULL OR id=?)
            )
            """;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Report report(Authentication auth, UUID organization, UUID branch, LocalDate from, LocalDate until) {
        var actor = tenants.resolveActor(auth);
        var roles = actor.getRoles().stream().map(PermissionCatalog::canonicalRole).collect(Collectors.toSet());
        if (Collections.disjoint(roles, READ) || roles.contains("SOPORTE_PLATAFORMA") || !OrderFinanceScope.has(auth, "reports.read")) {
            throw new AccessDeniedException("No tienes permiso para consultar estos indicadores operativos.");
        }
        var scope = tenants.operationalScopeForActor(actor, organization, branch);
        // A seat-scoped role cannot acquire a comparison merely by adding a corporate role.
        if (roles.contains("GERENTE_SEDE") && !roles.contains("SUPER_ADMIN") && !Objects.equals(scope.branchId(), actor.getPrimaryBranchId())) {
            throw new AccessDeniedException("Selecciona tu sede asignada para consultar los indicadores.");
        }
        LocalDate today = LocalDate.now(clock.withZone(LIMA));
        from = from == null ? today.minusDays(29) : from;
        until = until == null ? today : until;
        if (from.getYear() < 1900 || until.isAfter(today) || until.isBefore(from) || ChronoUnit.DAYS.between(from, until) > 92) {
            throw new IllegalArgumentException("Selecciona un período de hasta93 días sin fechas futuras.");
        }
        LocalDateTime start = utc(from.atStartOfDay(LIMA).toInstant());
        LocalDateTime end = utc(until.plusDays(1).atStartOfDay(LIMA).toInstant());
        LocalDateTime observed = utc(clock.instant());
        if (end.isAfter(observed)) end = observed;
        LocalDateTime absenceCutoff = utc(today.minusDays(14).atStartOfDay(LIMA).toInstant());
        boolean financials = OrderFinanceScope.has(auth, "payments.read");
        boolean inventory = OrderFinanceScope.has(auth, "inventory.read");

        var branches = jdbc.query(SCOPE + """
                , members AS (
                  SELECT c.branch_id,COUNT(*) FILTER(WHERE c.status='ACTIVO') AS active,
                    COUNT(*) FILTER(WHERE c.status='ACTIVO' AND EXISTS(
                      SELECT 1 FROM memberships m WHERE m.client_id=c.id AND m.status='VIGENTE'
                        AND m.start_date<=? AND m.end_date>=? AND m.end_date<=?)) AS expiring,
                    COUNT(*) FILTER(WHERE c.status='ACTIVO' AND c.created_at<? AND NOT EXISTS(
                      SELECT 1 FROM member_attendance a WHERE a.client_id=c.id AND a.checked_at_utc>=? AND a.checked_at_utc<?)) AS absent
                  FROM clients c JOIN scope b ON b.id=c.branch_id GROUP BY c.branch_id
                ), visits AS (
                  SELECT c.branch_id,COUNT(*) AS visits,COUNT(DISTINCT a.client_id) AS visitors
                  FROM member_attendance a JOIN clients c ON c.id=a.client_id JOIN scope b ON b.id=c.branch_id
                  WHERE a.checked_at_utc>=? AND a.checked_at_utc<? GROUP BY c.branch_id
                )
                SELECT b.id,b.name,COALESCE(m.active,0),COALESCE(v.visits,0),COALESCE(v.visitors,0),
                  COALESCE(m.expiring,0),COALESCE(m.absent,0)
                FROM scope b LEFT JOIN members m ON m.branch_id=b.id LEFT JOIN visits v ON v.branch_id=b.id ORDER BY b.name,b.id
                """, (r, n) -> new Branch(r.getObject(1, UUID.class), r.getString(2), r.getLong(3), r.getLong(4), r.getLong(5), r.getLong(6), r.getLong(7), null, null),
                scope.parameters(today, today, today.plusDays(7), absenceCutoff, absenceCutoff, observed, start, end));

        Map<UUID, Finance> money = financials ? finance(scope, start, end) : Map.of();
        Map<UUID, Long> held = inventory ? quarantine(scope) : Map.of();
        var rows = branches.stream().map(row -> new Branch(row.id(), row.name(), row.activeMembers(), row.attendance(), row.uniqueVisitors(),
                row.expiringMembers(), row.withoutAttendance14Days(), financials ? money.getOrDefault(row.id(), new Finance(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, 0, 0, 0, 0)) : null,
                inventory ? held.getOrDefault(row.id(), 0L) : null)).toList();
        var heat = jdbc.query(SCOPE + """
                SELECT EXTRACT(ISODOW FROM a.checked_at_utc AT TIME ZONE 'UTC' AT TIME ZONE 'America/Lima')::int,
                  EXTRACT(HOUR FROM a.checked_at_utc AT TIME ZONE 'UTC' AT TIME ZONE 'America/Lima')::int,COUNT(*)
                FROM member_attendance a JOIN clients c ON c.id=a.client_id JOIN scope b ON b.id=c.branch_id
                WHERE a.checked_at_utc>=? AND a.checked_at_utc<? GROUP BY 1,2 ORDER BY 1,2
                """, (r, n) -> new HeatCell(r.getInt(1), r.getInt(2), r.getLong(3)), scope.parameters(start, end));
        return new Report(from.toString(), until.toString(), clock.instant().toString(), "America/Lima", "CURRENT_MEMBER_BRANCH",
                "SANDBOX_PAYMENT_AND_REFUND_REGISTRATION_DATE", "NOT_AVAILABLE", "NOT_VERIFIED", rows, heat);
    }

    private Map<UUID, Finance> finance(TenantScopeResolver.OperationalScope scope, LocalDateTime start, LocalDateTime end) {
        var values = jdbc.query(SCOPE + """
                , receipts AS (
                  SELECT r.branch_id,SUM(r.amount_pen) AS gross FROM order_payment_receipts r JOIN scope b ON b.id=r.branch_id
                  WHERE r.organization_id=? AND r.environment='SANDBOX' AND r.recorded_at_utc>=? AND r.recorded_at_utc<? GROUP BY r.branch_id
                ), refunds AS (
                  SELECT f.branch_id,SUM(f.amount_pen) AS returned FROM order_payment_refunds f
                  JOIN scope b ON b.id=f.branch_id JOIN order_payment_receipts r ON r.id=f.receipt_id
                  WHERE f.organization_id=? AND r.environment='SANDBOX' AND f.recorded_at_utc>=? AND f.recorded_at_utc<? GROUP BY f.branch_id
                ), reviews AS (
                  SELECT r.branch_id,COUNT(*) AS pending FROM order_payment_receipts r JOIN scope b ON b.id=r.branch_id
                  JOIN supplement_orders o ON o.id=r.order_id
                  WHERE r.organization_id=? AND r.environment='SANDBOX' AND (o.financial_review_required OR
                    (r.status='REVIEW' AND NOT EXISTS(SELECT 1 FROM order_return_settlements s WHERE s.receipt_id=r.id AND s.receipt_revision_before=r.revision-1 AND s.hold_released))) GROUP BY r.branch_id
                ), missing AS (
                  SELECT o.branch_id,COUNT(*) AS total FROM supplement_orders o JOIN scope b ON b.id=o.branch_id
                  WHERE o.payment_environment='SANDBOX' AND o.payment_status IN ('VERIFICADO','DEVUELTO')
                    AND NOT EXISTS(SELECT 1 FROM order_payment_receipts r WHERE r.order_id=o.id) GROUP BY o.branch_id
                ), registers AS (
                  SELECT c.branch_id,COUNT(*) FILTER(WHERE c.status='ABIERTA') AS opened,
                    COUNT(*) FILTER(WHERE c.status='CERRADA' AND c.closed_at_utc>=? AND c.closed_at_utc<?
                      AND c.declared_closing_pen IS NOT NULL AND c.declared_closing_pen<>c.expected_closing_pen) AS variance
                  FROM cash_registers c JOIN scope b ON b.id=c.branch_id WHERE c.organization_id=? AND c.payment_environment='SANDBOX' GROUP BY c.branch_id
                )
                SELECT b.id,COALESCE(r.gross,0),COALESCE(f.returned,0),COALESCE(v.pending,0),COALESCE(m.total,0),COALESCE(c.opened,0),COALESCE(c.variance,0)
                FROM scope b LEFT JOIN receipts r ON r.branch_id=b.id LEFT JOIN refunds f ON f.branch_id=b.id
                  LEFT JOIN reviews v ON v.branch_id=b.id LEFT JOIN missing m ON m.branch_id=b.id LEFT JOIN registers c ON c.branch_id=b.id
                """, (r, n) -> Map.entry(r.getObject(1, UUID.class), new Finance(r.getBigDecimal(2), r.getBigDecimal(3), r.getBigDecimal(2).subtract(r.getBigDecimal(3)), r.getLong(4), r.getLong(5), r.getLong(6), r.getLong(7))),
                scope.parameters(scope.organizationId(), start, end, scope.organizationId(), start, end, scope.organizationId(), start, end, scope.organizationId()));
        return values.stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private Map<UUID, Long> quarantine(TenantScopeResolver.OperationalScope scope) {
        return jdbc.query(SCOPE + """
                SELECT s.branch_id,SUM(l.quantity-COALESCE(q.quantity,0)) FROM order_return_lines l
                JOIN order_return_settlements s ON s.id=l.settlement_id JOIN scope b ON b.id=s.branch_id
                JOIN order_payment_receipts r ON r.id=s.receipt_id AND r.environment='SANDBOX'
                LEFT JOIN LATERAL(SELECT SUM(quantity) AS quantity FROM inventory_quarantine_reviews q
                  WHERE q.source_line_id=l.id AND q.action IN ('RELEASE','DISCARD')) q ON true
                WHERE s.organization_id=? AND l.disposition='QUARANTINE' GROUP BY s.branch_id
                """, (r, n) -> Map.entry(r.getObject(1, UUID.class), r.getLong(2)), scope.parameters(scope.organizationId()))
                .stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private static LocalDateTime utc(Instant value) { return LocalDateTime.ofInstant(value, ZoneOffset.UTC); }
}
