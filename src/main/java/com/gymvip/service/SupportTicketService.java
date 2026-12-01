package com.gymvip.service;

import com.gymvip.model.SupportTicketPolicy;

import com.gymvip.entity.Account;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.service.AuditService;
import com.gymvip.security.PermissionCatalog;
import com.gymvip.security.StaffAccessPolicy;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class SupportTicketService {
    private static final String TICKET_COLUMNS = """
            id, organization_id AS "organizationId", branch_id AS "branchId",
            reporter_id AS "reporterId", assigned_to AS "assignedTo", subject, description,
            status, resolution_reason AS "resolutionReason", created_at AS "createdAt", updated_at AS "updatedAt"
            """;
    private final JdbcTemplate jdbc;
    private final TenantScopeResolver scope;
    private final AuditService audit;

    public SupportTicketService(JdbcTemplate jdbc, TenantScopeResolver scope, AuditService audit) {
        this.jdbc = jdbc;
        this.scope = scope;
        this.audit = audit;
    }

    private Account actor(String email) {
        Account actor = scope.resolveActorByEmail(email);
        if (!"ACTIVO".equalsIgnoreCase(actor.getStatus()) || actor.isMustChangePassword()
                || actor.getRoles().stream().noneMatch(PermissionCatalog::isStaffRole)) {
            throw StaffAccessPolicy.denied();
        }
        return actor;
    }

    private boolean isOperator(Account actor) {
        return StaffAccessPolicy.hasRole(actor, "SUPER_ADMIN")
                || StaffAccessPolicy.hasRole(actor, "SOPORTE_PLATAFORMA");
    }

    private Map<String,Object> presented(Account actor,Map<String,Object> ticket) {
        var result=new java.util.LinkedHashMap<String,Object>(ticket);
        boolean modify=SupportTicketPolicy.canModify(actor,(UUID)ticket.get("reporterId"),String.valueOf(ticket.get("status")));
        result.put("capabilities",Map.of("canEdit",modify,"canDelete",modify,"canReply",true,"canManageStatus",isOperator(actor)));
        return result;
    }
    @Transactional(readOnly = true)
    public List<Map<String, Object>> list(String email) {
        Account actor=actor(email);List<Map<String,Object>> rows;
        if(StaffAccessPolicy.hasRole(actor,"SUPER_ADMIN")) rows=jdbc.queryForList("SELECT "+TICKET_COLUMNS+" FROM platform_support_tickets WHERE deleted_at IS NULL ORDER BY updated_at DESC,id DESC LIMIT 100");
        else if(isOperator(actor)) rows=jdbc.queryForList("SELECT "+TICKET_COLUMNS+" FROM platform_support_tickets WHERE deleted_at IS NULL AND (assigned_to IS NULL OR assigned_to=?) ORDER BY updated_at DESC,id DESC LIMIT 100",actor.getId());
        else {var selected=scope.operationalScopeForActor(actor,null,null);rows=jdbc.queryForList("SELECT "+TICKET_COLUMNS+" FROM platform_support_tickets WHERE deleted_at IS NULL AND organization_id=? AND (?::uuid IS NULL OR branch_id=?) ORDER BY updated_at DESC,id DESC LIMIT 100",selected.organizationId(),selected.branchId(),selected.branchId());}
        return rows.stream().map(ticket->presented(actor,ticket)).toList();
    }

    @Transactional
    public Map<String, Object> create(String email, UUID requestId, String subject, String description) {
        return create(email,requestId,subject,description,null,null);
    }
    @Transactional
    public Map<String,Object> create(String email,UUID requestId,String subject,String description,UUID organizationId,UUID branchId) {
        Account actor=actor(email);
        if(StaffAccessPolicy.hasRole(actor,"SOPORTE_PLATAFORMA") && !StaffAccessPolicy.hasRole(actor,"SUPER_ADMIN")) throw StaffAccessPolicy.denied();
        if (requestId == null) throw new IllegalArgumentException("Indica el identificador de la solicitud.");
        subject = requiredText(subject, 4, 140);
        description = requiredText(description, 12, 4000);
        var selected = scope.operationalScopeForActor(actor, organizationId, branchId);
        UUID id = UUID.randomUUID();
        int inserted = jdbc.update("""
                INSERT INTO platform_support_tickets(id, organization_id, branch_id, reporter_id, request_id, subject, description)
                VALUES (?,?,?,?,?,?,?) ON CONFLICT(reporter_id, request_id) DO NOTHING
                """, id, selected.organizationId(), selected.branchId(), actor.getId(), requestId, subject, description);
        UUID savedId = jdbc.queryForObject("SELECT id FROM platform_support_tickets WHERE reporter_id=? AND request_id=?",
                UUID.class, actor.getId(), requestId);
        var saved = authorized(actor, savedId, false);
        if (!selected.organizationId().equals(saved.get("organizationId"))
                || !java.util.Objects.equals(selected.branchId(),saved.get("branchId"))
                || !subject.equals(saved.get("subject")) || !description.equals(saved.get("description"))) {
            throw new ConflictException("El identificador ya corresponde a otra solicitud.");
        }
        if (inserted == 1) {
            audit.recordEvent(email, "CREATE_SERVICE_TICKET", "SupportTicket", id.toString(), "Solicitud de ayuda registrada");
        }
        return saved;
    }

    private String requiredText(String text, int minimum, int maximum) {
        if (text == null || text.trim().length() < minimum || text.trim().length() > maximum) {
            throw new IllegalArgumentException("Completa el texto requerido dentro del tamaño permitido.");
        }
        return text.trim();
    }

    private Map<String, Object> load(UUID id, boolean lock) {
        return jdbc.queryForList("SELECT " + TICKET_COLUMNS + " FROM platform_support_tickets WHERE id=? AND deleted_at IS NULL"
                        + (lock ? " FOR UPDATE" : ""), id).stream().findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Solicitud de soporte no encontrada."));
    }

    private Map<String, Object> authorized(Account actor, UUID id, boolean lock) {
        var ticket = load(id, lock);
        if (StaffAccessPolicy.hasRole(actor, "SUPER_ADMIN")) return ticket;
        if (isOperator(actor)) {
            if (ticket.get("assignedTo") != null && !actor.getId().equals(ticket.get("assignedTo"))) {
                throw StaffAccessPolicy.denied();
            }
            return ticket;
        }
        scope.effectiveOrganizationId(actor, (UUID) ticket.get("organizationId"));
        if (!scope.isCompanyWideRole(actor)) {
            UUID branch = scope.effectiveBranchId(actor, null);
            if (!branch.equals(ticket.get("branchId"))) throw StaffAccessPolicy.denied();
        }
        return ticket;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> detail(String email, UUID id) {
        var actor = actor(email);
        var ticket = authorized(actor, id, false);
        return Map.of("ticket", presented(actor,ticket), "attachments", jdbc.queryForList("""
                SELECT id,file_name AS "fileName",content_type AS "contentType",size_bytes AS "sizeBytes",created_at AS "createdAt"
                FROM managed_images WHERE ticket_id=? ORDER BY created_at,id
                """, id), "messages", jdbc.queryForList("""
                SELECT id, author_id AS "authorId", message, created_at AS "createdAt"
                FROM platform_support_messages WHERE ticket_id=? ORDER BY created_at,id
                """, id));
    }

    @Transactional
    public Map<String, Object> reply(String email, UUID id, UUID requestId, String message) {
        Account actor = actor(email);
        authorized(actor, id, true);
        if (requestId == null) throw new IllegalArgumentException("Indica el identificador del mensaje.");
        message = requiredText(message, 2, 4000);
        var existing = jdbc.queryForList("""
                SELECT id,author_id,message FROM platform_support_messages WHERE ticket_id=? AND request_id=?
                """, id, requestId);
        if (!existing.isEmpty()) {
            var saved = existing.getFirst();
            if (!actor.getId().equals(saved.get("author_id")) || !message.trim().equals(saved.get("message"))) {
                throw new ConflictException("El identificador ya corresponde a otro mensaje.");
            }
            return Map.of("id", saved.get("id"));
        }
        UUID messageId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO platform_support_messages(id,ticket_id,author_id,request_id,message) VALUES (?,?,?,?,?)
                """, messageId, id, actor.getId(), requestId, message.trim());
        if (isOperator(actor)) {
            jdbc.update("""
                    UPDATE platform_support_tickets SET assigned_to=COALESCE(assigned_to,?),updated_at=NOW() WHERE id=?
                    """, actor.getId(), id);
        } else {
            jdbc.update("UPDATE platform_support_tickets SET status='OPEN',resolution_reason=NULL,updated_at=NOW() WHERE id=?",
                    id);
        }
        audit.recordEvent(email, "REPLY_SERVICE_TICKET", "SupportTicket", id.toString(), "Respuesta registrada");
        return Map.of("id", messageId);
    }

    @Transactional
    public Map<String, Object> changeStatus(String email, UUID id, String status, String reason) {
        Account actor = actor(email);
        if (!isOperator(actor)) throw StaffAccessPolicy.denied();
        if (!List.of("IN_PROGRESS", "RESOLVED").contains(status)) {
            throw new IllegalArgumentException("Estado de soporte inválido.");
        }
        reason = requiredText(reason, 8, 2000);
        authorized(actor, id, true);
        jdbc.update("""
                UPDATE platform_support_tickets SET status=?,resolution_reason=?,assigned_to=COALESCE(assigned_to,?),
                    updated_at=NOW() WHERE id=?
                """, status, reason.trim(), actor.getId(), id);
        audit.recordEvent(email, "STATUS_SERVICE_TICKET", "SupportTicket", id.toString(), status);
        return load(id, false);
    }
    @Transactional
    public Map<String,Object> update(String email,UUID id,String subject,String description) {
        Account actor=actor(email);var ticket=authorized(actor,id,true);
        if(!SupportTicketPolicy.canModify(actor,(UUID)ticket.get("reporterId"),String.valueOf(ticket.get("status")))) throw StaffAccessPolicy.denied();
        subject=requiredText(subject,4,140);description=requiredText(description,12,4000);
        jdbc.update("UPDATE platform_support_tickets SET subject=?,description=?,updated_at=NOW() WHERE id=?",subject,description,id);
        audit.recordEvent(email,"UPDATE_SERVICE_TICKET","SupportTicket",id.toString(),"Asunto y descripción actualizados");
        return presented(actor,load(id,false));
    }
    @Transactional
    public void delete(String email,UUID id,String reason) {
        Account actor=actor(email);var ticket=authorized(actor,id,true);
        if(!SupportTicketPolicy.canModify(actor,(UUID)ticket.get("reporterId"),String.valueOf(ticket.get("status")))) throw StaffAccessPolicy.denied();
        reason=requiredText(reason,8,800);
        jdbc.update("UPDATE platform_support_tickets SET deleted_at=NOW(),deleted_by=?,updated_at=NOW() WHERE id=?",actor.getId(),id);
        audit.recordEvent(email,"DELETE_SERVICE_TICKET","SupportTicket",id.toString(),"Retirada de la bandeja. Motivo: "+reason);
    }

}
