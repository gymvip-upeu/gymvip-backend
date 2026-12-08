package com.gymvip.controller;

import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.repository.B2CExperienceRepository;
import com.gymvip.repository.SaasPlatformRepository;
import com.gymvip.service.CompanyInvitationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@RestController
public class PublicSaasController {

    private final SaasPlatformRepository saasPlatformRepository;
    private final B2CExperienceRepository b2cRepository;
    private final CompanyInvitationService invitations;
    private final com.gymvip.service.AffiliationPushService affiliationPush;

    public PublicSaasController(SaasPlatformRepository saasPlatformRepository,
                                B2CExperienceRepository b2cRepository, CompanyInvitationService invitations,
                                com.gymvip.service.AffiliationPushService affiliationPush) {
        this.saasPlatformRepository = saasPlatformRepository;
        this.b2cRepository = b2cRepository;
        this.invitations = invitations;
        this.affiliationPush = affiliationPush;
    }

    @GetMapping("/api/v1/public/gyms")
    public ResponseEntity<List<Map<String, Object>>> publicGyms(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String city,
            @RequestParam(required = false) String district,
            @RequestParam(required = false) BigDecimal minPricePen,
            @RequestParam(required = false) BigDecimal maxPricePen,
            @RequestParam(required = false) String amenity
    ) {
        if (minPricePen != null && minPricePen.signum() < 0 || maxPricePen != null && maxPricePen.signum() < 0
                || minPricePen != null && maxPricePen != null && minPricePen.compareTo(maxPricePen) > 0) {
            throw new IllegalArgumentException("Selecciona un rango de precios válido.");
        }
        return ResponseEntity.ok(b2cRepository.listPublicGymsShowcase(q, city, district, minPricePen, maxPricePen, amenity));
    }

    @GetMapping("/api/v1/public/gyms/{slugOrId}")
    public ResponseEntity<Map<String, Object>> publicGymDetail(@PathVariable String slugOrId) {
        return ResponseEntity.ok(b2cRepository.getPublicGymDetail(slugOrId));
    }

    @GetMapping("/api/v1/public/saas-plans")
    public ResponseEntity<List<Map<String, Object>>> publicSaasPlans() {
        return ResponseEntity.ok(saasPlatformRepository.listSaasPlans());
    }

    @GetMapping("/api/v1/public/saas-trial-policy")
    public ResponseEntity<com.gymvip.model.SaasLicensePolicy.TrialPolicy> publicTrialPolicy() {
        return ResponseEntity.ok(com.gymvip.model.SaasLicensePolicy.publicTrialPolicy());
    }

    public record PublicCompanyOnboardingRequest(
            @NotBlank String businessName,
            String commercialName,
            @NotBlank String ruc,
            @NotBlank String city,
            @NotBlank String district,
            String address,
            @NotBlank String contactName,
            @NotBlank @Email String contactEmail,
            @NotBlank String contactPhone,
            Integer branchesCount,
            Integer estimatedMembers,
            String requestedPlanCode,
            String message,
            boolean legalAccepted,
            String legalVersion
    ) {}

    @PostMapping("/api/v1/public/company-requests")
    public ResponseEntity<Map<String, Object>> submitCompanyRequest(@Valid @RequestBody PublicCompanyOnboardingRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(saasPlatformRepository.submitCompanyRequest(
                request.businessName(),
                request.commercialName(),
                request.ruc(),
                request.city(),
                request.district(),
                request.address(),
                request.contactName(),
                request.contactEmail(),
                request.contactPhone(),
                request.branchesCount() != null ? request.branchesCount() : 1,
                request.estimatedMembers() != null ? request.estimatedMembers() : 100,
                request.requestedPlanCode(),
                request.message(),
                request.legalAccepted(),
                request.legalVersion()
        ));
    }

    @GetMapping("/api/v1/public/company-requests/{trackingCode}")
    public ResponseEntity<Map<String, Object>> trackCompanyRequest(@PathVariable String trackingCode) {
        return ResponseEntity.ok(saasPlatformRepository.trackCompanyRequest(trackingCode)
                .orElseThrow(() -> new ResourceNotFoundException("Código de seguimiento no encontrado.")));
    }

    @GetMapping({"/api/v1/legal/documents","/api/v1/public/legal/documents"})
    public ResponseEntity<List<Map<String, Object>>> legalDocuments() {
        return ResponseEntity.ok(b2cRepository.listActiveLegalDocuments());
    }

    @PostMapping("/api/v1/public/company-requests/{trackingCode}/devices")
    public ResponseEntity<com.gymvip.service.AffiliationPushService.Subscription> subscribeCompanyRequest(
            @PathVariable String trackingCode,@Valid @RequestBody com.gymvip.service.AffiliationPushService.RequestDevice device) {
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(affiliationPush.subscribe(trackingCode,device));
    }

    @GetMapping("/api/v1/public/company-requests/{trackingCode}/devices/{installationId}")
    public ResponseEntity<com.gymvip.service.AffiliationPushService.Subscription> companyRequestSubscription(
            @PathVariable String trackingCode,@PathVariable java.util.UUID installationId) {
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(affiliationPush.subscription(trackingCode,installationId));
    }

    @DeleteMapping("/api/v1/public/company-requests/{trackingCode}/devices/{installationId}")
    public ResponseEntity<Void> unsubscribeCompanyRequest(@PathVariable String trackingCode,@PathVariable java.util.UUID installationId) {
        affiliationPush.unsubscribe(trackingCode,installationId);
        return ResponseEntity.noContent().cacheControl(org.springframework.http.CacheControl.noStore()).build();
    }

    public record CompanyActivationRequest(
            @NotBlank @jakarta.validation.constraints.Pattern(regexp = "[a-f0-9]{64}") String token,
            @NotBlank @jakarta.validation.constraints.Size(max = 72) String password,
            Boolean legalAccepted, @jakarta.validation.constraints.Size(max=30) String legalVersion
    ) {}

    @PostMapping("/api/v1/public/company-activation")
    public ResponseEntity<Void> activateCompanyAccount(@Valid @RequestBody CompanyActivationRequest request) {
        invitations.activate(request.token(), request.password(), Boolean.TRUE.equals(request.legalAccepted()), request.legalVersion());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/v1/app/releases/latest")
    public ResponseEntity<Map<String, Object>> latestAppRelease(
            @RequestParam(defaultValue = "ANDROID") String platform,
            @RequestParam(defaultValue = "PRODUCTION") String channel,
            @RequestParam(required = false) Integer currentVersionCode
    ) {
        return ResponseEntity.ok(b2cRepository.getLatestAppRelease(platform, channel, currentVersionCode));
    }
}
