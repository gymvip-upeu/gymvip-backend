package com.gymvip.service;

import com.gymvip.dto.CreatePlanRequest;
import com.gymvip.dto.UpdatePlanRequest;
import com.gymvip.dto.UpdatePlanStatusRequest;
import com.gymvip.dto.PlanResponse;
import com.gymvip.entity.Plan;
import com.gymvip.entity.PlanVersion;
import com.gymvip.enums.PlanStatus;
import com.gymvip.exception.DuplicatePlanNameException;
import com.gymvip.exception.InvalidPlanException;
import com.gymvip.exception.PlanNotFoundException;
import com.gymvip.mapper.PlanMapper;
import com.gymvip.repository.PlanRepository;
import com.gymvip.repository.PlanVersionRepository;
import com.gymvip.service.AuditService;
import com.gymvip.service.PlanService;
import com.gymvip.security.PlanOwnershipPolicy;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class PlanServiceImpl implements PlanService {

    private final PlanRepository planRepository;
    private final PlanVersionRepository planVersionRepository;
    private final PlanMapper planMapper;
    private final AuditService auditService;

    public PlanServiceImpl(PlanRepository planRepository,
                           PlanVersionRepository planVersionRepository,
                           PlanMapper planMapper,
                           AuditService auditService) {
        this.planRepository = planRepository;
        this.planVersionRepository = planVersionRepository;
        this.planMapper = planMapper;
        this.auditService = auditService;
    }

    @Override
    @Transactional
    public PlanResponse createPlan(CreatePlanRequest request, String actorEmail) {
        return createPlan(request, actorEmail, TenantScopeResolver.DEFAULT_ORG_ID);
    }

    @Override
    @Transactional
    public PlanResponse createPlan(CreatePlanRequest request, String actorEmail, UUID organizationId) {
        if (organizationId == null) throw new IllegalArgumentException("Selecciona una empresa para gestionar sus planes.");
        String trimmedName = request.name() != null ? request.name().trim() : "";
        if (planRepository.existsByOrganizationIdAndNameIgnoreCase(organizationId, trimmedName)) {
            throw new DuplicatePlanNameException("Ya existe un plan registrado con el nombre: " + trimmedName);
        }

        Plan plan = planMapper.toEntity(request);
        plan.setOrganizationId(organizationId);
        plan.validateInvariants();

        Plan saved = planRepository.save(plan);

        PlanVersion versionSnapshot = PlanVersion.snapshot(saved);
        planVersionRepository.save(versionSnapshot);

        auditService.recordEvent(
                actorEmail,
                "CREATE_PLAN",
                "Plan",
                saved.getId().toString(),
                "Plan creado: " + saved.getName() + " | S/ " + saved.getPricePen() + " | " + saved.getDurationDays() + " días"
        );

        return planMapper.toResponse(saved);
    }

    @Override
    @Transactional
    public PlanResponse updatePlan(UUID id, UpdatePlanRequest request, String actorEmail) {
        return updatePlan(id, request, actorEmail, TenantScopeResolver.DEFAULT_ORG_ID);
    }

    @Override
    @Transactional
    public PlanResponse updatePlan(UUID id, UpdatePlanRequest request, String actorEmail, UUID organizationId) {
        if (organizationId == null) throw new IllegalArgumentException("Selecciona una empresa para gestionar sus planes.");
        Plan plan = planRepository.findById(id)
                .orElseThrow(() -> new PlanNotFoundException("Plan no encontrado con ID: " + id));
        PlanOwnershipPolicy.requireOwner(organizationId, plan.getOrganizationId());

        if (request.accessTerms()!=null && request.expectedVersion()==null) throw new InvalidPlanException("Actualiza el catálogo antes de cambiar la modalidad del plan.");
        if (request.expectedVersion()!=null && request.expectedVersion().intValueExact()!=plan.getVersion()) {
            throw new com.gymvip.exception.ConflictException("El plan cambió. Consulta la versión actual antes de guardar.");
        }

        String trimmedName = request.name() != null ? request.name().trim() : "";
        if (planRepository.existsByOrganizationIdAndNameIgnoreCaseAndIdNot(organizationId, trimmedName, id)) {
            throw new DuplicatePlanNameException("Ya existe otro plan registrado con el nombre: " + trimmedName);
        }

        plan.setConditions(request.conditions() == null ? null : request.conditions().trim());
        plan.setName(trimmedName);
        plan.setDescription(request.description() != null ? request.description().trim() : null);
        plan.setDurationDays(request.durationDays());
        plan.setPricePen(request.pricePen());
        plan.setBenefits(request.benefits() != null ? request.benefits().trim() : null);
        if (request.accessTerms() != null) plan.setAccessTerms(request.accessTerms().toTerms());
        plan.validateInvariants();
        plan.incrementVersion();

        Plan updated = planRepository.save(plan);

        PlanVersion versionSnapshot = PlanVersion.snapshot(updated);
        planVersionRepository.save(versionSnapshot);

        auditService.recordEvent(
                actorEmail,
                "UPDATE_PLAN",
                "Plan",
                updated.getId().toString(),
                "Plan actualizado a versión " + updated.getVersion() + ": " + updated.getName() + " | S/ " + updated.getPricePen()
        );

        return planMapper.toResponse(updated);
    }

    @Override
    @Transactional
    public PlanResponse setStatus(UUID id, UpdatePlanStatusRequest request, String actorEmail) {
        return setStatus(id, request, actorEmail, TenantScopeResolver.DEFAULT_ORG_ID);
    }

    @Override
    @Transactional
    public PlanResponse setStatus(UUID id, UpdatePlanStatusRequest request, String actorEmail, UUID organizationId) {
        if (organizationId == null) throw new IllegalArgumentException("Selecciona una empresa para gestionar sus planes.");
        Plan plan = planRepository.findById(id)
                .orElseThrow(() -> new PlanNotFoundException("Plan no encontrado con ID: " + id));
        PlanOwnershipPolicy.requireOwner(organizationId, plan.getOrganizationId());

        String targetStatus = request.status() != null ? request.status().trim().toUpperCase() : "";
        if (!targetStatus.equals(PlanStatus.ACTIVO.name()) && !targetStatus.equals(PlanStatus.INACTIVO.name())) {
            throw new InvalidPlanException("Estado no válido: " + targetStatus + ". Valores permitidos: ACTIVO, INACTIVO");
        }

        plan.setStatus(targetStatus);
        plan.setUpdatedAt(LocalDateTime.now());
        Plan saved = planRepository.save(plan);

        auditService.recordEvent(
                actorEmail,
                "SET_PLAN_STATUS",
                "Plan",
                saved.getId().toString(),
                "Estado de plan " + saved.getName() + " cambiado a: " + targetStatus
        );

        return planMapper.toResponse(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public PlanResponse getPlanById(UUID id) {
        return getPlanById(id, TenantScopeResolver.DEFAULT_ORG_ID);
    }

    @Override
    @Transactional(readOnly = true)
    public PlanResponse getPlanById(UUID id, UUID organizationId) {
        if (organizationId == null) throw new IllegalArgumentException("Selecciona una empresa para gestionar sus planes.");
        return planRepository.findById(id)
                .filter(plan -> organizationId.equals(plan.getOrganizationId()))
                .map(planMapper::toResponse)
                .orElseThrow(() -> new PlanNotFoundException("Plan no encontrado con ID: " + id));
    }

    @Override
    @Transactional(readOnly = true)
    public List<PlanResponse> listPlans(String status) {
        return listPlans(status, TenantScopeResolver.DEFAULT_ORG_ID);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PlanResponse> listPlans(String status, UUID organizationId) {
        if (organizationId == null) throw new IllegalArgumentException("Selecciona una empresa para gestionar sus planes.");
        List<Plan> plans;
        if (status != null && !status.isBlank()) {
            plans = planRepository.findByOrganizationIdAndStatus(organizationId, status.trim().toUpperCase(java.util.Locale.ROOT));
        } else {
            plans = planRepository.findByOrganizationId(organizationId);
        }
        return plans.stream().map(planMapper::toResponse).collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    public PlanVersion getLatestVersion(UUID planId) {
        return planVersionRepository.findFirstByPlanIdOrderByVersionNumberDesc(planId)
                .orElseThrow(() -> new PlanNotFoundException("Versión del plan no encontrada para ID: " + planId));
    }
}
