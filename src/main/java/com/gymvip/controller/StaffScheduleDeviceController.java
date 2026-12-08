package com.gymvip.controller;

import com.gymvip.service.StaffScheduleDeviceService;
import jakarta.validation.Valid;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/member-app/schedule-devices")
@PreAuthorize("isAuthenticated()")
public class StaffScheduleDeviceController {
    private final StaffScheduleDeviceService service;
    public StaffScheduleDeviceController(StaffScheduleDeviceService service){this.service=service;}
    @PostMapping
    public ResponseEntity<?> register(Authentication auth,@Valid @RequestBody StaffScheduleDeviceService.Device device){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.register(auth.getName(),(String)auth.getDetails(),device));}
    @PostMapping("/unregister")
    public ResponseEntity<?> unregister(Authentication auth,@Valid @RequestBody StaffScheduleDeviceService.Device device){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.unregister(auth.getName(),(String)auth.getDetails(),device));}
}
