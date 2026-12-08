package com.gymvip.controller;

import com.gymvip.service.LoyaltyBenefitAgendaService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/loyalty/benefit-agenda")
public class LoyaltyBenefitAgendaController {
    private final LoyaltyBenefitAgendaService service;
    public LoyaltyBenefitAgendaController(LoyaltyBenefitAgendaService service){this.service=service;}
    public record Command(@NotNull UUID requestId,@NotBlank String action,@NotNull @Min(0) @DecimalMax("2147483646") @Digits(integer=10,fraction=0) BigDecimal expectedRequestRevision,@NotNull @Min(0) @DecimalMax("2147483646") @Digits(integer=10,fraction=0) BigDecimal expectedAppointmentRevision,UUID responsibleId,LocalDateTime startsAtLima,@Min(15) @Max(180) @Digits(integer=3,fraction=0) BigDecimal durationMinutes,@NotBlank @Size(min=8,max=300) String reason,@AssertTrue boolean confirmed){}
    @GetMapping @PreAuthorize("hasAuthority('members.read') or hasAuthority('training.classes.notifications')")
    public ResponseEntity<?> list(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@RequestParam(required=false) LocalDate from,@RequestParam(required=false) LocalDate until,@RequestParam(defaultValue="0") int page){return response(service.list(auth,organizationId,branchId,from,until,page));}
    @GetMapping("/assigned") @PreAuthorize("isAuthenticated()")
    public ResponseEntity<?> assigned(Authentication auth,@RequestParam(defaultValue="0") int page){return response(service.assigned(auth,page));}
    @GetMapping("/responsibles") @PreAuthorize("hasAuthority('members.update')")
    public ResponseEntity<?> candidates(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@RequestParam String search){return response(service.candidates(auth,organizationId,branchId,search));}
    @GetMapping("/requests/{id}") @PreAuthorize("hasAuthority('members.read') or hasAuthority('training.classes.notifications')")
    public ResponseEntity<?> detail(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@PathVariable UUID id){return response(service.detail(auth,organizationId,branchId,id));}
    @GetMapping("/requests/{id}/availability") @PreAuthorize("hasAuthority('members.update')")
    public ResponseEntity<?> availability(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@PathVariable UUID id,@RequestParam UUID responsibleId,@RequestParam String startsAtLima,@RequestParam int durationMinutes){return response(service.availability(auth,organizationId,branchId,id,responsibleId,localMinute(startsAtLima),durationMinutes));}
    @PostMapping("/requests/{id}/commands") @PreAuthorize("hasAuthority('members.update')")
    public ResponseEntity<?> command(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@PathVariable UUID id,@Valid @RequestBody Command c){return response(service.command(auth,organizationId,branchId,id,new LoyaltyBenefitAgendaService.Command(c.requestId(),c.action(),c.expectedRequestRevision().intValueExact(),c.expectedAppointmentRevision().intValueExact(),c.responsibleId(),c.startsAtLima(),c.durationMinutes()==null?null:c.durationMinutes().intValueExact(),c.reason(),c.confirmed())));}
    private static ResponseEntity<?> response(Object value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
    private static LocalDateTime localMinute(String value){
        try{if(value==null||!value.matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}"))throw new IllegalArgumentException();return LocalDateTime.parse(value);}
        catch(RuntimeException invalid){throw new IllegalArgumentException("Indica una fecha y hora válida de Lima, sin segundos ni zona horaria.");}
    }
}
