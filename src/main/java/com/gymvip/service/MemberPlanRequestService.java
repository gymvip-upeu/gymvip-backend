package com.gymvip.service;

import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.repository.MemberPlanRequestRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Service
public class MemberPlanRequestService {
    public record RequestResponse(UUID id, UUID planId, String planName, int durationDays,
                                  BigDecimal pricePen, String status, OffsetDateTime requestedAt) {
        static RequestResponse from(MemberPlanRequestRepository.RequestRow row) {
            return new RequestResponse(row.id(), row.planId(), row.planName(), row.durationDays(),
                    row.pricePen(), row.status(), row.requestedAt());
        }
    }

    public record SubmitResult(RequestResponse request, boolean created) {}

    public record StaffRequest(UUID id, UUID clientId, String memberCode, String firstName,
                               String lastName, String email, UUID planId, String planName,
                               int durationDays, BigDecimal pricePen, String status,
                               OffsetDateTime requestedAt) {
        static StaffRequest from(MemberPlanRequestRepository.StaffRequestRow row) {
            return new StaffRequest(row.id(), row.clientId(), row.memberCode(), row.firstName(),
                    row.lastName(), row.email(), row.planId(), row.planName(), row.durationDays(),
                    row.pricePen(), row.status(), row.requestedAt());
        }
    }

    public record CreateRequest(UUID planId) {}

    private static final List<String> VALID_STATUSES = List.of("PENDIENTE", "ATENDIDA", "RECHAZADA", "CANCELADA");

    private final MemberPlanRequestRepository requests;
    private final MemberWorkspaceService members;
    private final AuditService audit;

    public MemberPlanRequestService(MemberPlanRequestRepository requests,
                                    MemberWorkspaceService members,
                                    AuditService audit) {
        this.requests = requests;
        this.members = members;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public RequestResponse currentForMember(String actorEmail) {
        UUID clientId = members.ownClient(actorEmail);
        return requests.findPendingForClient(clientId).map(RequestResponse::from).orElse(null);
    }

    @Transactional
    public SubmitResult submitForMember(String actorEmail, UUID planId) {
        UUID clientId = members.ownClient(actorEmail);
        var plan = requests.findActivePlanForRequest(planId)
                .orElseThrow(() -> new ResourceNotFoundException("El plan ya no está disponible."));

        var pending = requests.findPendingForClient(clientId);
        if (pending.isPresent()) {
            var current = pending.get();
            if (current.planId().equals(planId)) return new SubmitResult(RequestResponse.from(current), false);
            throw new ConflictException("Ya tienes una solicitud pendiente para " + current.planName() + ". Espera su revisión antes de enviar otra.");
        }

        var inserted = requests.insertPending(clientId, plan);
        if (inserted.isPresent()) {
            var request = inserted.get();
            audit.recordEvent(actorEmail, "REQUEST_MEMBERSHIP_PLAN", "MembershipPlanRequest",
                    request.id().toString(), request.planName());
            return new SubmitResult(RequestResponse.from(request), true);
        }

        // El índice único parcial evita dos solicitudes pendientes incluso con peticiones simultáneas.
        var concurrent = requests.findPendingForClient(clientId)
                .orElseThrow(() -> new ConflictException("No se pudo registrar la solicitud. Inténtalo nuevamente."));
        if (concurrent.planId().equals(planId)) return new SubmitResult(RequestResponse.from(concurrent), false);
        throw new ConflictException("Ya tienes una solicitud pendiente para " + concurrent.planName() + ". Espera su revisión antes de enviar otra.");
    }

    @Transactional(readOnly = true)
    public List<StaffRequest> listForStaff(String status, UUID organizationId, UUID branchId) {
        if (organizationId == null) throw new IllegalArgumentException("No se pudo resolver la empresa de la sesión.");
        String normalized = status == null || status.isBlank() ? null : status.trim().toUpperCase(java.util.Locale.ROOT);
        if (normalized != null && !VALID_STATUSES.contains(normalized)) {
            throw new IllegalArgumentException("El estado de solicitud no es válido.");
        }
        return requests.listForStaff(normalized, organizationId, branchId,
                com.gymvip.security.TenantScopeResolver.DEFAULT_BRANCH_ID).stream().map(StaffRequest::from).toList();
    }
}
