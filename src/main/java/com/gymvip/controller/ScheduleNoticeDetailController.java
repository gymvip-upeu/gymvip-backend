package com.gymvip.controller;

import com.gymvip.service.ScheduleNoticeDetailService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/member-app/inbox")
public class ScheduleNoticeDetailController {
    private final ScheduleNoticeDetailService service;
    public ScheduleNoticeDetailController(ScheduleNoticeDetailService service){this.service=service;}
    @GetMapping("/{id}/schedule")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ScheduleNoticeDetailService.Detail> detail(@PathVariable String id,Authentication auth){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.load(auth.getName(),id));
    }
    @GetMapping("/{id}/schedule/push-eligibility")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ScheduleNoticeDetailService.PushEligibility> eligible(@PathVariable String id,Authentication auth){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.pushEligibility(auth.getName(),id));
    }
    @GetMapping("/{id}/schedule/notice")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<com.gymvip.service.MemberWorkspaceService.MemberInboxItem> notice(@PathVariable String id,Authentication auth){
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.notice(auth.getName(),id));
    }
}
