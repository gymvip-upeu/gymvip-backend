package com.gymvip.features.support.api;

import com.gymvip.features.support.application.SupportTicketService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/support/tickets")
@PreAuthorize("isAuthenticated()")
public class SupportTicketController {
    private final SupportTicketService tickets;

    public SupportTicketController(SupportTicketService tickets) {
        this.tickets = tickets;
    }

    public record CreateRequest(@NotNull UUID requestId, @NotBlank @Size(min = 4, max = 140) String subject,
                                @NotBlank @Size(min = 12, max = 4000) String description, UUID organizationId, UUID branchId) {
        public CreateRequest(UUID requestId,String subject,String description){this(requestId,subject,description,null,null);}
    }
    public record MessageRequest(@NotNull UUID requestId,
                                 @NotBlank @Size(min = 2, max = 4000) String message) {}
    public record StatusRequest(@NotNull @Pattern(regexp = "IN_PROGRESS|RESOLVED") String status,
                                @NotBlank @Size(min = 8, max = 2000) String reason) {}

    @GetMapping
    public List<Map<String, Object>> list(Authentication auth) {
        return tickets.list(auth.getName());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(Authentication auth, @Valid @RequestBody CreateRequest request) {
        return tickets.create(auth.getName(), request.requestId(), request.subject(), request.description(),request.organizationId(),request.branchId());
    }

    public record UpdateRequest(@NotBlank @Size(min=4,max=140) String subject,@NotBlank @Size(min=12,max=4000) String description) {}
    public record DeleteRequest(@NotBlank @Size(min=8,max=800) String reason) {}
    @PutMapping("/{id}")
    public Map<String,Object> update(Authentication auth,@PathVariable UUID id,@Valid @RequestBody UpdateRequest request){return tickets.update(auth.getName(),id,request.subject(),request.description());}
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(Authentication auth,@PathVariable UUID id,@Valid @RequestBody DeleteRequest request){tickets.delete(auth.getName(),id,request.reason());}
    @GetMapping("/{id}")
    public Map<String, Object> detail(Authentication auth, @PathVariable UUID id) {
        return tickets.detail(auth.getName(), id);
    }

    @PostMapping("/{id}/messages")
    public Map<String, Object> message(Authentication auth, @PathVariable UUID id,
                                        @Valid @RequestBody MessageRequest request) {
        return tickets.reply(auth.getName(), id, request.requestId(), request.message());
    }

    @PostMapping("/{id}/status")
    public Map<String, Object> status(Authentication auth, @PathVariable UUID id,
                                    @Valid @RequestBody StatusRequest request) {
        return tickets.changeStatus(auth.getName(), id, request.status(), request.reason());
    }
}
