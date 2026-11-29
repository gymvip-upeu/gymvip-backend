package com.gymvip.features.communications.api;

import com.gymvip.security.TenantScopeResolver;
import com.gymvip.features.reporting.application.AuditService;
import com.gymvip.exception.ResourceNotFoundException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * Endpoints para gestión de comunicados oficiales del club (gym_announcements) y outbox push.
 */
@RestController
@RequestMapping("/api/v1/announcements")
public class AnnouncementController {

    private final JdbcTemplate jdbc;

    private final TenantScopeResolver scope;
    private final AuditService audit;

    public AnnouncementController(JdbcTemplate jdbc, TenantScopeResolver scope, AuditService audit) {
        this.jdbc = jdbc;
        this.scope = scope;
        this.audit = audit;
    }

    public record AnnouncementDto(
            UUID id,
            @NotBlank @Size(max = 200) String title,
            @NotBlank String message,
            String category,
            String targetAudience,
            boolean isActive,
            UUID facilityId,
            String createdBy,
            String createdAtUtc
    ) {}

    public record CreateAnnouncementRequest(
            @NotBlank @Size(max = 200) String title,
            @NotBlank String message,
            String category,
            String targetAudience,
            UUID facilityId,
            boolean sendPush
    ) {}

    public record DraftRequest(@NotBlank @Size(max = 200) String title,
                               @NotBlank @Size(max = 2000) String message) {}

    public record Draft(UUID id, String title, String message, String category) {}

    @GetMapping("/drafts")
    @PreAuthorize("hasAuthority('communications.drafts')")
    public List<Draft> listDrafts(@RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId, Authentication auth) {
        var actor = scope.resolveActor(auth);
        var selected = scope.operationalScopeForActor(actor, organizationId, branchId);
        UUID org = selected.organizationId();
        UUID branch = selected.branchId();
        return jdbc.query("""
            SELECT id, title, message, category FROM gym_announcements
            WHERE NOT is_active AND draft_branch_id IS NOT NULL AND organization_id=?
                AND (CAST(? AS uuid) IS NULL OR draft_branch_id=?)
            ORDER BY created_at_utc DESC LIMIT 50
        """, (row, index) -> new Draft(row.getObject("id", UUID.class), row.getString("title"),
                row.getString("message"), row.getString("category")), org, branch, branch);
    }

    @PostMapping("/drafts")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('communications.drafts')")
    @Transactional
    public Draft createDraft(@Valid @RequestBody DraftRequest request, @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId, Authentication auth) {
        var actor = scope.resolveActor(auth);
        var selected = scope.operationalScopeForActor(actor, organizationId, branchId);
        UUID org = selected.organizationId();
        UUID branch = selected.branchId();
        if (branch == null) throw new IllegalArgumentException("Selecciona una sede para el borrador.");
        var draft = new Draft(UUID.randomUUID(), request.title().trim(), request.message().trim(), "COMUNICADO");
        jdbc.update("""
            INSERT INTO gym_announcements (id, title, message, category, target_audience, is_active, created_by, organization_id, draft_branch_id)
            VALUES (?, ?, ?, ?, 'TODOS', false, ?, ?, ?)
        """, draft.id(), draft.title(), draft.message(), draft.category(), auth.getName(), org, branch);
        audit.recordEvent(auth.getName(), "CREATE_ANNOUNCEMENT_DRAFT", "Announcement", draft.id().toString(), "Borrador registrado.");
        return draft;
    }

    @PatchMapping("/drafts/{id}/publish")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ADMIN_EMPRESA')")
    @Transactional
    public void publishDraft(@PathVariable UUID id, @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId, Authentication auth) {
        var selected = scope.operationalScope(auth, organizationId, branchId);
        UUID org = selected.organizationId();
        if (jdbc.update("""
            UPDATE gym_announcements SET is_active=true, created_at_utc=CURRENT_TIMESTAMP
            WHERE id=? AND organization_id=? AND draft_branch_id IS NOT NULL AND NOT is_active
                AND (CAST(? AS uuid) IS NULL OR draft_branch_id=?)
        """, id, org, selected.branchId(), selected.branchId()) == 0) {
            throw new ResourceNotFoundException("Borrador pendiente no encontrado.");
        }
        audit.recordEvent(auth.getName(), "PUBLISH_ANNOUNCEMENT_DRAFT", "Announcement", id.toString(), "Publicado en la bandeja de avisos.");
    }

    @GetMapping
    public List<AnnouncementDto> listAnnouncements(@RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId, Authentication auth) {
        var selected = scope.operationalScope(auth, organizationId, branchId);
        UUID organization = selected.organizationId();
        return jdbc.query("""
            SELECT id, title, message, category, target_audience, is_active, facility_id, created_by, created_at_utc
            FROM gym_announcements
            WHERE is_active = true AND organization_id=?
                AND (CAST(? AS uuid) IS NULL OR draft_branch_id IS NULL OR draft_branch_id=?)
            ORDER BY created_at_utc DESC LIMIT 50
        """, (r, n) -> new AnnouncementDto(
                r.getObject("id", UUID.class),
                r.getString("title"),
                r.getString("message"),
                r.getString("category"),
                r.getString("target_audience"),
                r.getBoolean("is_active"),
                r.getObject("facility_id", UUID.class),
                r.getString("created_by"),
                r.getTimestamp("created_at_utc") != null ? r.getTimestamp("created_at_utc").toInstant().toString() : ""
        ), organization, selected.branchId(), selected.branchId());
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ADMIN_EMPRESA','GERENTE','GERENTE_GENERAL','GERENTE_SEDE')")
    @Transactional
    public ResponseEntity<AnnouncementDto> createAnnouncement(@Valid @RequestBody CreateAnnouncementRequest request, @RequestParam(required=false) UUID organizationId, @RequestParam(required=false) UUID branchId, Authentication auth) {
        UUID id = UUID.randomUUID();
        String category = (request.category() != null && !request.category().isBlank()) ? request.category().toUpperCase() : "COMUNICADO";
        String audience = (request.targetAudience() != null && !request.targetAudience().isBlank()) ? request.targetAudience().toUpperCase() : "TODOS";
        String author = auth.getName();
        var actor = scope.resolveActor(auth);
        var selected = scope.operationalScopeForActor(actor, organizationId, branchId);
        UUID organization = selected.organizationId();
        if (request.facilityId() != null) {
            UUID branch = jdbc.query("SELECT COALESCE(branch_id, ?) FROM gym_services WHERE id=?",
                    (row, index) -> row.getObject(1, UUID.class), TenantScopeResolver.DEFAULT_BRANCH_ID, request.facilityId())
                    .stream().findFirst().orElseThrow(() -> new ResourceNotFoundException("Área no encontrada."));
            var areaScope = scope.operationalScopeForActor(actor, organization, branch);
            if (selected.branchId() != null && !selected.branchId().equals(areaScope.branchId()))
                throw new org.springframework.security.access.AccessDeniedException("El área pertenece a otra sede.");
        }

        jdbc.update("""
            INSERT INTO gym_announcements (id, title, message, category, target_audience, is_active, facility_id, created_by, organization_id, draft_branch_id)
            VALUES (?, ?, ?, ?, ?, true, ?, ?, ?, ?)
        """, id, request.title(), request.message(), category, audience, request.facilityId(), author, organization, selected.branchId());

        if (request.sendPush()) {
            String idempotencyKey = "announcement_push_" + id;
            jdbc.update("""
                INSERT INTO notification_outbox (id, idempotency_key, channel, recipient, title, payload, status, inbox_item_id)
                VALUES (?, ?, 'PUSH', 'ALL_MEMBERS', ?, ?, 'PENDING', ?)
                ON CONFLICT (idempotency_key) DO NOTHING
            """, UUID.randomUUID(), idempotencyKey, request.title(), request.message(), id.toString());
        }

        return ResponseEntity.status(HttpStatus.CREATED).body(new AnnouncementDto(
                id, request.title(), request.message(), category, audience, true, request.facilityId(), author, new Date().toInstant().toString()
        ));
    }
}
