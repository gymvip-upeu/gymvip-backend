package com.gymvip.controller;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.gymvip.service.OwnEmailChangeService;
import com.gymvip.dto.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth/me/email-change")
@PreAuthorize("isAuthenticated()")
public class OwnEmailChangeController {
    private final OwnEmailChangeService service;
    public OwnEmailChangeController(OwnEmailChangeService service) { this.service=service; }
    public record Start(@Size(max=512) String newEmail,@NotBlank @Size(max=200) String password) {
        @Override public String toString() {return "Start[datos privados omitidos]";}
    }
    public record Confirm(@NotBlank @Pattern(regexp="[0-9]{6}") String code) {
        @Override public String toString() {return "Confirm[código omitido]";}
    }
    @PostMapping
    public ResponseEntity<OwnEmailChangeService.Challenge> start(Authentication auth,@Valid @RequestBody Start request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.start(auth.getName(),request.newEmail(),request.password()));
    }
    @PostMapping("/{id}/confirm")
    public ResponseEntity<Map<String,Boolean>> confirm(Authentication auth,@PathVariable UUID id,@Valid @RequestBody Confirm request) {
        service.confirm(auth.getName(),id,request.code());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("reauthenticationRequired",true));
    }

    @ExceptionHandler(OwnEmailChangeService.Failure.class)
    public ResponseEntity<ErrorResponse> handleEmailChangeFailure(OwnEmailChangeService.Failure failure,
                                                                 HttpServletRequest request) {
        HttpStatus status = switch (failure.problem()) {
            case SAME_ADDRESS, INVALID_EMAIL, INVALID_CODE -> HttpStatus.BAD_REQUEST;
            case INVALID_PASSWORD -> HttpStatus.FORBIDDEN;
            case DESTINATION_UNAVAILABLE, IN_PROGRESS, DELIVERY_UNAVAILABLE, DELIVERY_UNKNOWN -> HttpStatus.CONFLICT;
        };
        String correlationId = request.getHeader("X-Correlation-Id");
        if (correlationId == null || correlationId.isBlank()) correlationId = UUID.randomUUID().toString();
        var response = ResponseEntity.status(status).cacheControl(CacheControl.noStore());
        if (failure.retryAfterSeconds() != null) {
            response.header(HttpHeaders.RETRY_AFTER, failure.retryAfterSeconds().toString());
        }
        return response.body(new EmailChangeErrorResponse(status, failure, request.getRequestURI(), correlationId));
    }

    private static final class EmailChangeErrorResponse extends ErrorResponse {
        private final OwnEmailChangeService.Challenge challenge;

        private EmailChangeErrorResponse(HttpStatus status, OwnEmailChangeService.Failure failure, String path, String correlationId) {
            super(status.value(), status.getReasonPhrase(), "EMAIL_CHANGE_" + failure.problem().name(),
                    failure.getMessage(), path, correlationId);
            this.challenge = failure.pendingChallenge();
        }

        @JsonInclude(JsonInclude.Include.NON_NULL)
        public UUID getChallengeId() { return challenge == null ? null : challenge.challengeId(); }

        @JsonInclude(JsonInclude.Include.NON_NULL)
        public Integer getExpiresInMinutes() { return challenge == null ? null : challenge.expiresInMinutes(); }
    }
}
