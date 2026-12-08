package com.gymvip.controller;

import com.gymvip.service.TrainingSpaceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.math.BigDecimal;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/training/spaces")
public class TrainingSpaceController {
    private final TrainingSpaceService spaces;
    public TrainingSpaceController(TrainingSpaceService spaces) { this.spaces = spaces; }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('training.classes.manage','training.classes.roster')")
    public List<TrainingSpaceService.Space> list(Authentication auth, @RequestParam(required=false) UUID organizationId, @RequestParam UUID branchId) {
        return spaces.list(auth, organizationId, branchId);
    }

    public record Create(@NotBlank @Size(max=100) String name, @NotNull @Min(1) @Max(1000) @Digits(integer=4,fraction=0) BigDecimal capacity) { }
    public record Update(@NotBlank @Size(max=100) String name, @NotNull @Min(1) @Max(1000) @Digits(integer=4,fraction=0) BigDecimal capacity,
                         @NotBlank @Pattern(regexp="ACTIVO|INACTIVO") String status,
                         @NotNull @Min(1) @Digits(integer=19,fraction=0) @DecimalMax("9223372036854775806") BigDecimal expectedRevision) { }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('branches.manage')")
    public TrainingSpaceService.Space create(Authentication auth, @RequestParam(required=false) UUID organizationId,
                                              @RequestParam UUID branchId, @Valid @RequestBody Create request) {
        return spaces.create(auth, organizationId, branchId, request.name(), request.capacity().intValueExact());
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('branches.manage')")
    public TrainingSpaceService.Space update(Authentication auth, @RequestParam(required=false) UUID organizationId,
                                              @RequestParam UUID branchId, @PathVariable UUID id, @Valid @RequestBody Update request) {
        return spaces.update(auth, organizationId, branchId, id, request.name(), request.capacity().intValueExact(), request.status(), request.expectedRevision().longValueExact());
    }
}
