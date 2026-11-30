package com.gymvip.features.memberships.api;
import com.gymvip.features.memberships.application.MembershipPlanRequestService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.*;
@RestController
@RequestMapping("/api/v1/member-app/plan-requests")
@PreAuthorize("hasRole('CLIENTE')")
public class MemberPlanRequestController {
    private final MembershipPlanRequestService service;
    public MemberPlanRequestController(MembershipPlanRequestService service){this.service=service;}
    public record Request(@NotNull UUID planId){}
    @GetMapping("/current") public ResponseEntity<Map<String,Object>> current(Authentication auth){
        var request=service.current(auth.getName());
        return request==null?ResponseEntity.noContent().build():ResponseEntity.ok(request);
    }
    @PostMapping public Map<String,Object> submit(@Valid @RequestBody Request request,Authentication auth){return service.submit(auth.getName(),request.planId());}
}
