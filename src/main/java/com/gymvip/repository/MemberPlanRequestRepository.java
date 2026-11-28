package com.gymvip.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class MemberPlanRequestRepository {
    public record PlanRow(UUID id, String name, int durationDays, BigDecimal pricePen) {}

    public record RequestRow(UUID id, UUID planId, String planName, int durationDays,
                             BigDecimal pricePen, String status, OffsetDateTime requestedAt) {}

    public record StaffRequestRow(UUID id, UUID clientId, String memberCode, String firstName,
                                  String lastName, String email, UUID planId, String planName,
                                  int durationDays, BigDecimal pricePen, String status,
                                  OffsetDateTime requestedAt) {}

    private final JdbcTemplate jdbc;

    public MemberPlanRequestRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<PlanRow> findActivePlanForRequest(UUID planId) {
        return jdbc.query("""
                SELECT id, name, duration_days, price_pen
                FROM plans
                WHERE id = ? AND status = 'ACTIVO'
                FOR SHARE
                """, (row, index) -> new PlanRow(
                row.getObject("id", UUID.class), row.getString("name"),
                row.getInt("duration_days"), row.getBigDecimal("price_pen")
        ), planId).stream().findFirst();
    }

    public Optional<RequestRow> findPendingForClient(UUID clientId) {
        return jdbc.query("""
                SELECT id, plan_id, plan_name, duration_days, price_pen, status, requested_at
                FROM membership_plan_requests
                WHERE client_id = ? AND status = 'PENDIENTE'
                ORDER BY requested_at DESC, id DESC
                LIMIT 1
                """, (row, index) -> mapRequest(row), clientId).stream().findFirst();
    }

    public Optional<RequestRow> insertPending(UUID clientId, PlanRow plan) {
        UUID id = UUID.randomUUID();
        return jdbc.query("""
                INSERT INTO membership_plan_requests
                    (id, client_id, plan_id, plan_name, duration_days, price_pen, status)
                SELECT ?, ?, ?, ?, ?, ?, 'PENDIENTE'
                WHERE NOT EXISTS (
                    SELECT 1 FROM membership_plan_requests
                    WHERE client_id = ? AND status = 'PENDIENTE'
                )
                ON CONFLICT (client_id) WHERE status = 'PENDIENTE' DO NOTHING
                RETURNING id, plan_id, plan_name, duration_days, price_pen, status, requested_at
                """, (row, index) -> mapRequest(row), id, clientId, plan.id(), plan.name(),
                plan.durationDays(), plan.pricePen(), clientId).stream().findFirst();
    }

    public List<StaffRequestRow> listForStaff(String status, UUID organizationId, UUID branchId, UUID defaultBranchId) {
        return jdbc.query("""
                SELECT r.id, r.client_id, c.member_code, c.first_name, c.last_name, c.email,
                       r.plan_id, r.plan_name, r.duration_days, r.price_pen, r.status, r.requested_at
                FROM membership_plan_requests r
                JOIN clients c ON c.id = r.client_id
                JOIN branches b ON b.id = COALESCE(c.branch_id, ?::uuid)
                WHERE b.organization_id = ?
                  AND (?::uuid IS NULL OR b.id = ?::uuid)
                  AND (?::varchar IS NULL OR r.status = ?::varchar)
                ORDER BY CASE WHEN r.status = 'PENDIENTE' THEN 0 ELSE 1 END,
                         r.requested_at ASC, r.id ASC
                LIMIT 250
                """, (row, index) -> new StaffRequestRow(
                row.getObject("id", UUID.class), row.getObject("client_id", UUID.class),
                row.getString("member_code"), row.getString("first_name"), row.getString("last_name"),
                row.getString("email"), row.getObject("plan_id", UUID.class), row.getString("plan_name"),
                row.getInt("duration_days"), row.getBigDecimal("price_pen"), row.getString("status"),
                row.getObject("requested_at", OffsetDateTime.class)
        ), defaultBranchId, organizationId, branchId, branchId, status, status);
    }

    private static RequestRow mapRequest(java.sql.ResultSet row) throws java.sql.SQLException {
        return new RequestRow(
                row.getObject("id", UUID.class), row.getObject("plan_id", UUID.class),
                row.getString("plan_name"), row.getInt("duration_days"), row.getBigDecimal("price_pen"),
                row.getString("status"), row.getObject("requested_at", OffsetDateTime.class)
        );
    }
}
