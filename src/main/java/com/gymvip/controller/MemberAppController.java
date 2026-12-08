package com.gymvip.controller;

import com.gymvip.service.MemberWorkspaceService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/v1/member-app")
@PreAuthorize("hasAnyRole('CLIENTE','ADMIN','GERENTE','RECEPCION','AUDITOR')")
public class MemberAppController {
    private final MemberWorkspaceService service;
    private final com.gymvip.service.SupportNoticeService supportNotices;
    private final com.gymvip.service.AffiliationNoticeService affiliationNotices;
    private final com.gymvip.service.AffiliationPushService affiliationPush;
    private final com.gymvip.service.LoyaltyBenefitNoticeService benefitNotices;
    private final com.gymvip.service.ScheduleChangeNoticeService scheduleNotices;
    private final com.gymvip.service.AttendanceProcessingService attendanceProcessingService;

    public MemberAppController(
            MemberWorkspaceService service,
            com.gymvip.service.AttendanceProcessingService attendanceProcessingService,
            com.gymvip.service.SupportNoticeService supportNotices,
            com.gymvip.service.AffiliationNoticeService affiliationNotices,
            com.gymvip.service.AffiliationPushService affiliationPush,
            com.gymvip.service.LoyaltyBenefitNoticeService benefitNotices,
            com.gymvip.service.ScheduleChangeNoticeService scheduleNotices
    ) {
        this.service = service;
        this.attendanceProcessingService = attendanceProcessingService;
        this.supportNotices = supportNotices;
        this.affiliationNotices = affiliationNotices;
        this.affiliationPush = affiliationPush;this.benefitNotices=benefitNotices;this.scheduleNotices=scheduleNotices;
    }

    @GetMapping("/session")
    @PreAuthorize("isAuthenticated()")
    public Object session(Authentication auth) {
        return Map.of("mustChangePassword", service.mustChange(auth.getName()), "email", auth.getName());
    }

    @PostMapping("/password")
    @PreAuthorize("isAuthenticated()")
    public Object password(@Valid @RequestBody MemberWorkspaceService.PasswordChange request, Authentication auth) {
        service.changePassword(auth.getName(), request);
        return Map.of("changed", true, "requiresLogin", true);
    }

    public record FirstPassword(@jakarta.validation.constraints.NotBlank String newPassword) {}

    @PostMapping("/first-password")
    @PreAuthorize("hasRole('CLIENTE')")
    public ResponseEntity<?> firstPassword(@Valid @RequestBody FirstPassword request, Authentication auth) {
        service.createFirstPassword(auth.getName(), request.newPassword());
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(Map.of("changed", true, "requiresLogin", true));
    }

    @GetMapping("/me")
    public Object me(Authentication auth) {
        if (service.mustChange(auth.getName())) {
            throw new org.springframework.security.access.AccessDeniedException("Cambia la contraseña temporal antes de continuar.");
        }
        return service.workspace(service.ownClient(auth.getName()));
    }

    @PatchMapping("/profile")
    @PreAuthorize("hasRole('CLIENTE')")
    public Object updateProfile(@Valid @RequestBody MemberWorkspaceService.ProfileUpdate request, Authentication auth) {
        return service.updateOwnProfile(auth.getName(), request);
    }

    @GetMapping("/attendance")
    public Object attendance(Authentication auth) {
        if (service.mustChange(auth.getName())) {
            throw new org.springframework.security.access.AccessDeniedException("Cambia la contraseña temporal antes de continuar.");
        }
        return service.attendanceHistory(service.ownClient(auth.getName()));
    }

    @GetMapping("/qr")
    public Object dynamicQr(Authentication auth) {
        if (service.mustChange(auth.getName())) {
            throw new org.springframework.security.access.AccessDeniedException("Cambia la contraseña temporal antes de continuar.");
        }
        return service.generateDynamicQr(service.ownClient(auth.getName()));
    }

    @GetMapping("/favorites")
    public Object listFavorites(Authentication auth) {
        if (service.mustChange(auth.getName())) {
            throw new org.springframework.security.access.AccessDeniedException("Cambia la contraseña temporal antes de continuar.");
        }
        return service.listFavorites(service.ownClient(auth.getName()));
    }

    @GetMapping("/favorites/{id}")
    public Object getFavorite(@PathVariable UUID id, Authentication auth) {
        return service.getFavorite(service.ownClient(auth.getName()), id);
    }

    @PostMapping("/favorites")
    public Object addFavorite(@Valid @RequestBody MemberWorkspaceService.FavoriteRequest request, Authentication auth) {
        if (service.mustChange(auth.getName())) {
            throw new org.springframework.security.access.AccessDeniedException("Cambia la contraseña temporal antes de continuar.");
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(service.addFavorite(service.ownClient(auth.getName()), request));
    }

    @PutMapping("/favorites/{id}")
    public Object updateFavoriteNote(@PathVariable UUID id, @Valid @RequestBody MemberWorkspaceService.FavoriteNoteUpdate request, Authentication auth) {
        if (service.mustChange(auth.getName())) {
            throw new org.springframework.security.access.AccessDeniedException("Cambia la contraseña temporal antes de continuar.");
        }
        return service.updateFavoriteNote(service.ownClient(auth.getName()), id, request.notes());
    }

    @DeleteMapping("/favorites/{id}")
    public Object removeFavorite(@PathVariable UUID id, Authentication auth) {
        if (service.mustChange(auth.getName())) {
            throw new org.springframework.security.access.AccessDeniedException("Cambia la contraseña temporal antes de continuar.");
        }
        return service.removeFavorite(service.ownClient(auth.getName()), id);
    }

    @GetMapping("/faqs")
    @PreAuthorize("isAuthenticated()")
    public Object faqs() {
        return service.listFaqs();
    }

    @GetMapping("/services")
    @PreAuthorize("isAuthenticated()")
    public Object services() {
        return service.listServices();
    }

    @GetMapping("/inbox")
    @PreAuthorize("isAuthenticated()")
    public Object inbox(@RequestParam(defaultValue = "false") boolean archived, Authentication auth) {
        if (service.mustChange(auth.getName())) {
            throw new org.springframework.security.access.AccessDeniedException("Cambia la contraseña temporal antes de continuar.");
        }
        var items = new ArrayList<>(service.inboxForAccount(auth.getName(), archived));
        if (!archived) items.addAll(supportNotices.list(auth.getName()));
        items.addAll(affiliationNotices.list(auth.getName(), archived));items.addAll(benefitNotices.list(auth.getName(),archived));items.addAll(scheduleNotices.list(auth.getName(),archived));
        items.sort(Comparator.comparing(MemberWorkspaceService.MemberInboxItem::createdAt).reversed()
                .thenComparing(MemberWorkspaceService.MemberInboxItem::id));
        return items;
    }

    @GetMapping("/inbox/unread-count")
    @PreAuthorize("isAuthenticated()")
    public Object unreadInboxCount(Authentication auth) {
        if (service.mustChange(auth.getName())) {
            throw new org.springframework.security.access.AccessDeniedException("Cambia la contraseña temporal antes de continuar.");
        }
        return Map.of("unreadCount", service.unreadInboxCount(auth.getName()) + supportNotices.unreadCount(auth.getName()) + affiliationNotices.unreadCount(auth.getName()) + benefitNotices.unreadCount(auth.getName()) + scheduleNotices.unreadCount(auth.getName()));
    }

    @PostMapping("/inbox/{id}/archive")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Void> archiveInbox(@PathVariable String id, Authentication auth) {
        if (service.mustChange(auth.getName())) {
            throw new org.springframework.security.access.AccessDeniedException("Cambia la contraseña temporal antes de continuar.");
        }
        if (id.startsWith("schedule:")) scheduleNotices.archive(auth.getName(),id);
        else if (id.startsWith("benefit:")) benefitNotices.archive(auth.getName(), id);
        else if (id.startsWith("affiliation:")) affiliationNotices.archive(auth.getName(), id);
        else service.archiveInboxItem(auth.getName(), id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/inbox/{id}/read")
    @PreAuthorize("isAuthenticated()")
    public Object markInboxRead(@PathVariable String id, Authentication auth) {
        if (service.mustChange(auth.getName())) {
            throw new org.springframework.security.access.AccessDeniedException("Cambia la contraseña temporal antes de continuar.");
        }
        if (id.startsWith("schedule:")) return scheduleNotices.markRead(auth.getName(),id);
        if (id.startsWith("benefit:")) return benefitNotices.markRead(auth.getName(),id);
        if (id.startsWith("support:")) return supportNotices.markRead(auth.getName(), id);
        if (id.startsWith("affiliation:")) return affiliationNotices.markRead(auth.getName(), id);
        var clientOpt = service.findOwnClient(auth.getName());
        return clientOpt.isPresent()
                ? service.markInboxRead(clientOpt.get(), id)
                : service.markGeneralAnnouncementRead(auth.getName(), id);
    }

    @GetMapping("/consents")
    @PreAuthorize("hasRole('CLIENTE')")
    public Object getConsents(Authentication auth) {
        return service.getConsents(service.ownClient(auth.getName()));
    }

    @PostMapping("/consents")
    @PreAuthorize("hasRole('CLIENTE')")
    public Object saveConsents(@Valid @RequestBody MemberWorkspaceService.ConsentRequest request, Authentication auth) {
        return service.saveConsents(service.ownClient(auth.getName()), request);
    }

    @PostMapping("/delete-account")
    public ResponseEntity<MemberWorkspaceService.DeleteRequestResult> deleteAccount(
            @RequestBody(required = false) Map<String, String> body,
            Authentication auth
    ) {
        if (auth == null || !auth.isAuthenticated()) {
            throw new org.springframework.security.access.AccessDeniedException("Autenticación requerida para solicitar supresión de cuenta.");
        }
        String reason = (body != null && body.containsKey("reason")) ? body.get("reason") : "Solicitud voluntaria del titular";
        UUID clientId = service.ownClient(auth.getName());
        return ResponseEntity.ok(service.requestAccountDeletion(clientId, reason));
    }

    @PostMapping("/devices")
    @PreAuthorize("hasAnyRole('CLIENTE','SUPER_ADMIN')")
    public ResponseEntity<?> registerDevice(@Valid @RequestBody MemberWorkspaceService.DeviceTokenRegistration request, Authentication auth) {
        if (service.mustChange(auth.getName())) {
            throw new org.springframework.security.access.AccessDeniedException("Cambia la contraseña temporal antes de continuar.");
        }
        if (auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_SUPER_ADMIN"))) {
            return ResponseEntity.ok(affiliationPush.registerAdministrator(auth.getName(), request, (String) auth.getDetails()));
        }
        var clientOpt = service.findOwnClient(auth.getName());
        if (clientOpt.isPresent()) {
            return ResponseEntity.ok(service.registerDeviceToken(clientOpt.get(), request, (String) auth.getDetails()));
        }
        throw new org.springframework.security.access.AccessDeniedException("Solo los socios registran dispositivos de Avisos.");
    }

    @PostMapping("/devices/unregister")
    @PreAuthorize("hasAnyRole('CLIENTE','SUPER_ADMIN')")
    public ResponseEntity<?> unregisterDevice(@Valid @RequestBody MemberWorkspaceService.DeviceTokenRegistration request, Authentication auth) {
        if (auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_SUPER_ADMIN"))) {
            return ResponseEntity.ok(affiliationPush.unregisterAdministrator(auth.getName(), request, (String) auth.getDetails()));
        }
        return ResponseEntity.ok(service.unregisterDeviceToken(auth.getName(), request, (String) auth.getDetails()));
    }

    @PostMapping("/attendance/check-in")
    public com.gymvip.dto.AttendanceDtos.MemberCheckInResponse selfCheckIn(
            @Valid @RequestBody com.gymvip.dto.AttendanceDtos.MemberSelfCheckInRequest request,
            Authentication auth,
            jakarta.servlet.http.HttpServletRequest httpRequest
    ) {
        if (service.mustChange(auth.getName())) {
            throw new org.springframework.security.access.AccessDeniedException("Cambia la contraseña temporal antes de continuar.");
        }
        String ip = httpRequest != null ? httpRequest.getRemoteAddr() : "0.0.0.0";
        return attendanceProcessingService.processMemberSelfCheckIn(
                auth.getName(),
                request.challenge(),
                request.requestId(),
                ip
        );
    }
}
