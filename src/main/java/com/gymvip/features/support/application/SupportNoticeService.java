package com.gymvip.features.support.application;

import com.gymvip.entity.Account;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.features.members.application.MemberWorkspaceService.MemberInboxItem;
import com.gymvip.security.PermissionCatalog;
import com.gymvip.security.StaffAccessPolicy;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;

@Service
public class SupportNoticeService {
    private final JdbcTemplate jdbc;
    private final TenantScopeResolver scope;
    private final SupportTicketService tickets;

    public SupportNoticeService(JdbcTemplate jdbc, TenantScopeResolver scope, SupportTicketService tickets) {
        this.jdbc = jdbc; this.scope = scope; this.tickets = tickets;
    }

    private Account staff(String email) {
        Account actor = scope.resolveActorByEmail(email);
        if (actor.getRoles().stream().noneMatch(PermissionCatalog::isStaffRole)) return null;
        if (!"ACTIVO".equalsIgnoreCase(actor.getStatus()) || actor.isMustChangePassword()) throw StaffAccessPolicy.denied();
        return actor;
    }

    private Instant activity(Map<String, Object> ticket) {
        Object value = ticket.get("updatedAt") != null ? ticket.get("updatedAt") : ticket.get("createdAt");
        if (value instanceof Timestamp stamp) return stamp.toInstant();
        if (value instanceof OffsetDateTime date) return date.toInstant();
        if (value instanceof Instant instant) return instant;
        if (value instanceof LocalDateTime date) return date.toInstant(ZoneOffset.UTC);
        if (value instanceof java.util.Date date) return date.toInstant();
        if (value != null) return Instant.parse(value.toString());
        return Instant.EPOCH;
    }

    private String eventId(Map<String, Object> ticket) {
        Instant instant = activity(ticket);
        // PostgreSQL timestamps have microsecond precision. Preserve every database tick.
        long micros = Math.addExact(Math.multiplyExact(instant.getEpochSecond(), 1_000_000L), instant.getNano() / 1_000L);
        return "support:" + ticket.get("id") + ":" + micros;
    }

    @Transactional(readOnly = true)
    public List<MemberInboxItem> list(String email) {
        Account actor = staff(email);
        if (actor == null) return List.of();
        Set<String> read = new HashSet<>(jdbc.queryForList(
                "SELECT item_id FROM staff_inbox_reads WHERE account_id=? AND item_id LIKE 'support:%'", String.class, actor.getId()));
        return tickets.list(email).stream().map(ticket -> {
            String id = eventId(ticket);
            String status = switch (String.valueOf(ticket.get("status"))) {
                case "RESOLVED" -> "Resuelta";
                case "IN_PROGRESS" -> "En atención";
                default -> "Abierta";
            };
            return new MemberInboxItem(id, actor.getId().toString(), "Actualización de soporte",
                    status + " · " + String.valueOf(ticket.getOrDefault("subject", "Solicitud de soporte")),
                    "SOPORTE", activity(ticket).toString(), read.contains(id), false, false);
        }).toList();
    }

    @Transactional
    public Map<String, Object> markRead(String email, String itemId) {
        Account actor = staff(email);
        if (actor == null || tickets.list(email).stream().noneMatch(ticket -> eventId(ticket).equals(itemId))) {
            throw new ResourceNotFoundException("Aviso de soporte no encontrado.");
        }
        jdbc.update("""
                INSERT INTO staff_inbox_reads(id,account_id,item_id) VALUES (?,?,?)
                ON CONFLICT(account_id,item_id) DO NOTHING
                """, UUID.randomUUID(), actor.getId(), itemId);
        return Map.of("itemId", itemId, "read", true);
    }

    @Transactional(readOnly = true)
    public long unreadCount(String email) {
        Account actor = staff(email);
        if (actor == null) return 0;
        String visible; List<Object> parameters = new ArrayList<>(); parameters.add(actor.getId());
        if (StaffAccessPolicy.hasRole(actor, "SUPER_ADMIN")) visible = "TRUE";
        else if (StaffAccessPolicy.hasRole(actor, "SOPORTE_PLATAFORMA")) {
            visible = "(t.assigned_to IS NULL OR t.assigned_to=?)"; parameters.add(actor.getId());
        } else {
            var selected = scope.operationalScopeForActor(actor, null, null);
            visible = "t.organization_id=? AND (?::uuid IS NULL OR t.branch_id=?)";
            parameters.add(selected.organizationId()); parameters.add(selected.branchId()); parameters.add(selected.branchId());
        }
        Long count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM platform_support_tickets t
                WHERE t.deleted_at IS NULL AND NOT EXISTS (SELECT 1 FROM staff_inbox_reads r WHERE r.account_id=?
                    AND r.item_id=CONCAT('support:',t.id,':',(EXTRACT(EPOCH FROM t.updated_at)*1000000)::bigint))
                """ + " AND (" + visible + ")", Long.class, parameters.toArray());
        return count == null ? 0 : count;
    }
}
