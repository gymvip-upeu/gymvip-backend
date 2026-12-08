package com.gymvip.controller;

import com.gymvip.model.BusinessProfile;
import com.gymvip.model.BusinessType;
import com.gymvip.service.BusinessProfileService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.math.BigDecimal;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class BusinessProfileController {
    private final BusinessProfileService profiles;

    public BusinessProfileController(BusinessProfileService profiles) { this.profiles = profiles; }

    @GetMapping("/public/business-types")
    public List<BusinessType.Option> catalog() { return BusinessType.catalog(); }

    @GetMapping("/organization/business-profile")
    @PreAuthorize("hasAuthority('branches.read')")
    public BusinessProfile read(Authentication auth, @RequestParam(required = false) UUID organizationId) {
        return profiles.read(auth, organizationId);
    }

    public record Update(@NotNull BusinessType primaryType, @NotNull @Size(min = 1, max = 6) List<@NotNull BusinessType> disciplines,
                         @NotNull @PositiveOrZero @Digits(integer=19,fraction=0) @DecimalMax("9223372036854775806") BigDecimal expectedRevision) { }

    @PutMapping("/organization/business-profile")
    @PreAuthorize("hasAuthority('branches.manage')")
    public BusinessProfile save(Authentication auth, @RequestParam(required = false) UUID organizationId, @Valid @RequestBody Update update) {
        return profiles.save(auth, organizationId, update.primaryType(), update.disciplines(), update.expectedRevision().longValueExact());
    }
}
