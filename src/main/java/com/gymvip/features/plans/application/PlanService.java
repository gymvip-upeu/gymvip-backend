package com.gymvip.features.plans.application;

import com.gymvip.features.plans.dto.CreatePlanRequest;
import com.gymvip.features.plans.dto.UpdatePlanRequest;
import com.gymvip.features.plans.dto.UpdatePlanStatusRequest;
import com.gymvip.features.plans.dto.PlanResponse;
import com.gymvip.entity.PlanVersion;

import java.util.List;
import java.util.UUID;

public interface PlanService {
    PlanResponse createPlan(CreatePlanRequest request, String actorEmail, UUID organizationId);
    PlanResponse updatePlan(UUID id, UpdatePlanRequest request, String actorEmail, UUID organizationId);
    PlanResponse setStatus(UUID id, UpdatePlanStatusRequest request, String actorEmail, UUID organizationId);
    PlanResponse getPlanById(UUID id, UUID organizationId);
    List<PlanResponse> listPlans(String status, UUID organizationId);
    PlanResponse createPlan(CreatePlanRequest request, String actorEmail);
    PlanResponse updatePlan(UUID id, UpdatePlanRequest request, String actorEmail);
    PlanResponse setStatus(UUID id, UpdatePlanStatusRequest request, String actorEmail);
    PlanResponse getPlanById(UUID id);
    List<PlanResponse> listPlans(String status);
    PlanVersion getLatestVersion(UUID planId);
}
