package com.gymvip.service;

import com.gymvip.security.PermissionCatalog;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Core owns attribution; the bridge's global history is not a tenant API. */
@Service
public class ScopedCommunicationsHistory {
    private final JdbcTemplate jdbc;
    private final TenantScopeResolver scopes;
    public ScopedCommunicationsHistory(JdbcTemplate jdbc, TenantScopeResolver scopes) {
        this.jdbc = jdbc;
        this.scopes = scopes;
    }
    private TenantScopeResolver.OperationalScope authorizedScope(Authentication auth, UUID org, UUID branch) {
        var actor = scopes.resolveActor(auth);
        if (actor.getRoles() == null || actor.getRoles().stream().noneMatch(PermissionCatalog::isStaffRole)
                || !PermissionCatalog.hasPermission(actor.getRoles(), "communications.read")) {
            throw new AccessDeniedException("El historial de envíos requiere permisos de personal.");
        }
        return scopes.operationalScopeForActor(actor, org, branch);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> list(Authentication auth, UUID organizationId, UUID branchId,
                                    String status, String channel, String search, int page, int size) {
        var scope = authorizedScope(auth, organizationId, branchId);
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("Paginación de comunicaciones inválida.");
        String state = filter(status), selectedChannel = filter(channel);
        if (state != null && !Set.of("SOLICITADO", "ACEPTADO_PROVEEDOR", "ENVIADO", "ENTREGADO", "LEIDO", "FALLIDO", "DESCONOCIDO").contains(state)) {
            throw new IllegalArgumentException("Estado de comunicación inválido.");
        }
        if (selectedChannel != null && !Set.of("APP", "WHATSAPP", "EMAIL").contains(selectedChannel)) {
            throw new IllegalArgumentException("Canal de comunicación inválido.");
        }
        String term = search == null ? "" : search.strip();
        if (term.length() > 200) throw new IllegalArgumentException("La búsqueda admite hasta 200 caracteres.");
        String from = """
                FROM sent_reminder_dispatches d JOIN clients c ON c.id = d.client_id
                LEFT JOIN branches b ON b.id = c.branch_id
                WHERE d.dispatch_organization_id = ? AND (CAST(? AS uuid) IS NULL OR d.dispatch_branch_id = ?)
                  AND (CAST(? AS text) IS NULL OR d.status = ?)
                  AND (CAST(? AS text) IS NULL OR d.channel = ?)
                  AND position(lower(?) in lower(CASE WHEN c.branch_id = d.dispatch_branch_id AND b.organization_id = d.dispatch_organization_id
                    THEN c.first_name || ' ' || c.last_name ELSE 'Socio' END)) > 0
                """;
        Long count = jdbc.queryForObject("SELECT count(*) " + from, Long.class,
                scope.parameters(state, state, selectedChannel, selectedChannel, term));
        var rows = jdbc.queryForList("""
                SELECT d.id, d.idempotency_key AS "requestId", d.channel,
                       CASE WHEN c.branch_id = d.dispatch_branch_id AND b.organization_id = d.dispatch_organization_id THEN c.first_name || ' ' || c.last_name
                           ELSE 'Socio' END AS "clientName",
                       COALESCE(d.recipient_masked, '***') AS "recipientMasked",
                       d.rule_type AS "templateName", d.status, false AS "canRetry",
                       CASE WHEN d.error_message IS NOT NULL THEN 'No se pudo confirmar el envío.' END AS "errorMessage",
                       d.created_at AS "createdAt"
                """ + from + " ORDER BY d.created_at DESC, d.id LIMIT ? OFFSET ?",
                scope.parameters(state, state, selectedChannel, selectedChannel, term, size, (long) page * size));
        long total = count == null ? 0 : count;
        return Map.of("content", rows, "totalElements", total, "totalPages", (total + size - 1) / size,
                "currentPage", page, "size", size);
    }

    @Transactional(readOnly = true)
    public void verifyRetryOwnership(Authentication auth, UUID organizationId, UUID branchId, UUID id) {
        var scope = authorizedScope(auth, organizationId, branchId);
        Integer found = jdbc.queryForObject("""
                SELECT count(*) FROM sent_reminder_dispatches d
                WHERE d.dispatch_organization_id = ? AND (CAST(? AS uuid) IS NULL OR d.dispatch_branch_id = ?) AND d.id = ?
                """, Integer.class, scope.parameters(id));
        if (found == null || found != 1) throw new AccessDeniedException("Comunicación fuera del ámbito autorizado.");
    }

    private static String filter(String value) {
        return value == null || value.isBlank() || "TODOS".equalsIgnoreCase(value.strip())
                ? null : value.strip().toUpperCase(Locale.ROOT);
    }
}
