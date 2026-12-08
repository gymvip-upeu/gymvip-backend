package com.gymvip.controller;

import com.gymvip.dto.MembershipAccessCandidateDto;
import com.gymvip.service.MembershipAccessService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import java.util.List;

@RestController
@RequestMapping("/api/v1/memberships/clients/{clientId}/access")
public class MembershipAccessController {
    private final MembershipAccessService access;
    public MembershipAccessController(MembershipAccessService access) {this.access=access;}

    @GetMapping
    @PreAuthorize("hasAuthority('memberships.read')")
    public MembershipAccessService.Summary summary(Authentication auth,@PathVariable UUID clientId,
                @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) {
        return access.summary(auth,organizationId,branchId,clientId);
    }

    public record Student(@NotNull UUID requestId,UUID expectedVerificationId,@NotBlank @Size(max=160) String institution,
                          @NotBlank @Size(max=200) String evidenceReference,@NotNull LocalDate validFrom,@NotNull LocalDate validUntil,
                          @NotNull @AssertTrue Boolean evidenceReviewed) { }
    @GetMapping("/family-candidates")
    @PreAuthorize("hasAuthority('memberships.create')")
    public List<MembershipAccessCandidateDto> candidates(Authentication auth,@PathVariable UUID clientId,
                @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,@RequestParam String query) {
        return access.candidates(auth,organizationId,branchId,clientId,query);
    }
    @PostMapping("/student")
    @PreAuthorize("hasAuthority('members.update')")
    public MembershipAccessService.Summary verifyStudent(Authentication auth,@PathVariable UUID clientId,
                @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,@Valid @RequestBody Student request) {
        return access.verifyStudent(auth,organizationId,branchId,clientId,request.requestId(),request.expectedVerificationId(),
                request.institution(),request.evidenceReference(),request.validFrom(),request.validUntil());
    }
    public record RevokeStudent(@NotBlank @Size(min=5,max=300) String reason) { }
    @PostMapping("/student/{verificationId}/revoke")
    @PreAuthorize("hasAuthority('members.update')")
    public MembershipAccessService.Summary revokeStudent(Authentication auth,@PathVariable UUID clientId,@PathVariable UUID verificationId,
                @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,@Valid @RequestBody RevokeStudent request) {
        return access.revokeStudent(auth,organizationId,branchId,clientId,verificationId,request.reason());
    }

    public record Family(@NotNull UUID beneficiaryClientId,@NotBlank @Pattern(regexp="PAREJA|HIJO_A|PADRE_MADRE|OTRO") String relationship,
                         @NotNull @AssertTrue Boolean consentConfirmed,
                         @NotNull @PositiveOrZero @Digits(integer=19,fraction=0) @DecimalMax("9223372036854775806") BigDecimal expectedRevision) { }
    @PostMapping("/periods/{periodId}/beneficiaries")
    @PreAuthorize("hasAuthority('memberships.create')")
    public MembershipAccessService.Summary assignFamily(Authentication auth,@PathVariable UUID clientId,@PathVariable UUID periodId,
                @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,@Valid @RequestBody Family request) {
        return access.assignFamily(auth,organizationId,branchId,clientId,periodId,request.beneficiaryClientId(),request.relationship(),
                request.consentConfirmed(),request.expectedRevision().longValueExact());
    }
    public record RevokeFamily(@NotNull @PositiveOrZero @Digits(integer=19,fraction=0) @DecimalMax("9223372036854775806") BigDecimal expectedRevision) { }
    @PostMapping("/periods/{periodId}/beneficiaries/{beneficiaryId}/revoke")
    @PreAuthorize("hasAuthority('memberships.create')")
    public MembershipAccessService.Summary revokeFamily(Authentication auth,@PathVariable UUID clientId,@PathVariable UUID periodId,@PathVariable UUID beneficiaryId,
                @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,@Valid @RequestBody RevokeFamily request) {
        return access.revokeFamily(auth,organizationId,branchId,clientId,periodId,beneficiaryId,request.expectedRevision().longValueExact());
    }
}
