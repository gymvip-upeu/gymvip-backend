package com.gymvip.features.media.api;

import com.gymvip.features.media.application.ManagedImageService;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class ManagedImageController {
    private final ManagedImageService images;
    public ManagedImageController(ManagedImageService images) { this.images=images; }
    @PostMapping(value="/auth/me/avatar",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("isAuthenticated()")
    public Map<String,Object> avatar(Authentication auth,@RequestParam MultipartFile file) { return images.avatar(auth.getName(),file); }
    @GetMapping("/auth/me/avatar") @PreAuthorize("isAuthenticated()")
    public ResponseEntity<byte[]> avatar(Authentication auth) { return image(images.ownAvatar(auth.getName())); }
    @PostMapping(value="/organization/commercial-profile/media",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE')")
    public Map<String,Object> commercial(Authentication auth,@RequestParam(required=false) UUID organizationId,@RequestParam MultipartFile file) {
        return images.commercial(auth.getName(),organizationId,file);
    }
    @GetMapping("/organization/commercial-profile/media/{id}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ADMIN_EMPRESA','GERENTE_GENERAL','GERENTE')")
    public ResponseEntity<byte[]> preview(Authentication auth,@RequestParam(required=false) UUID organizationId,@PathVariable UUID id) {
        return image(images.commercialPreview(auth.getName(),organizationId,id));
    }
    @GetMapping("/public/media/{id}")
    public ResponseEntity<byte[]> published(@PathVariable UUID id) { return image(images.published(id)); }
    @PostMapping(value="/support/tickets/{ticket}/attachments",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("isAuthenticated()")
    public Map<String,Object> attachment(Authentication auth,@PathVariable UUID ticket,@RequestParam UUID requestId,@RequestParam MultipartFile file) {
        return images.attach(auth.getName(),ticket,requestId,file);
    }
    @GetMapping("/support/tickets/{ticket}/attachments/{id}") @PreAuthorize("isAuthenticated()")
    public ResponseEntity<byte[]> attachment(Authentication auth,@PathVariable UUID ticket,@PathVariable UUID id) {
        return image(images.attachment(auth.getName(),ticket,id));
    }
    private ResponseEntity<byte[]> image(ManagedImageService.Content content) {
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(content.type()))
            .header("X-Content-Type-Options","nosniff").header("Content-Security-Policy","default-src 'none'; sandbox")
            .cacheControl(CacheControl.noStore()).body(content.bytes());
    }
}
