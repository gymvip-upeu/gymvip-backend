package com.gymvip.controller;

import com.gymvip.service.CrmFollowupService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/api/v1/crm/followups")
@PreAuthorize("hasAuthority('members.read')")
public class CrmFollowupController {
    private final CrmFollowupService service;
    public CrmFollowupController(CrmFollowupService service){this.service=service;}
    @GetMapping public ResponseEntity<CrmFollowupService.Page> list(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@RequestParam(defaultValue="OPEN") String status,@RequestParam(defaultValue="MINE") String owner,@RequestParam(defaultValue="") String query,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="25") int size){return response(service.list(auth,organizationId,branchId,status,owner,query,page,size));}
    @GetMapping("/candidates") public ResponseEntity<List<CrmFollowupService.Candidate>> candidates(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@RequestParam String query){return response(service.candidates(auth,organizationId,branchId,query));}
    @GetMapping("/{id}") public ResponseEntity<CrmFollowupService.Detail> detail(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@PathVariable UUID id){return response(service.detail(auth,organizationId,branchId,id));}
    public record Command(@NotNull UUID requestId,@NotNull @Min(0) @DecimalMax("2147483646") @Digits(integer=10,fraction=0) BigDecimal expectedRevision,@NotNull UUID clientId,@NotBlank String action,@Size(max=140) String title,@Size(max=20) String category,LocalDate dueDate,@NotBlank @Size(min=8,max=500) String reason){CrmFollowupService.Command command(){return new CrmFollowupService.Command(requestId,expectedRevision.intValueExact(),clientId,action,title,category,dueDate,reason);}}
    @PostMapping @PreAuthorize("hasAuthority('members.read') and hasAuthority('members.update')") public ResponseEntity<CrmFollowupService.Result> create(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@Valid @RequestBody Command input){return response(service.command(auth,organizationId,branchId,null,input.command()));}
    @PostMapping("/{id}/commands") @PreAuthorize("hasAuthority('members.read') and hasAuthority('members.update')") public ResponseEntity<CrmFollowupService.Result> change(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam UUID branchId,@PathVariable UUID id,@Valid @RequestBody Command input){return response(service.command(auth,organizationId,branchId,id,input.command()));}
    private static <T> ResponseEntity<T> response(T value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
}
