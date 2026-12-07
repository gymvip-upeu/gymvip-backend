package com.gymvip.dto;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class MembershipTransfer {
    private MembershipTransfer() {}
    public record Destination(UUID id,String name) {}
    public record Eligibility(UUID membershipId,UUID organizationId,UUID originBranchId,String originBranchName,
                              String planName,boolean eligible,String reasonCode,UUID pendingTransferId,List<Destination> destinations) {}
    public record Create(@NotNull UUID requestId,@NotNull UUID membershipId,@NotNull UUID destinationBranchId,
                         @NotBlank @Size(max=500) String reason) {}
    public record Decision(@NotBlank @Pattern(regexp="APROBADA|RECHAZADA") String status,@NotBlank @Size(max=500) String reason) {}
    public record Policy(boolean allowed,long revision) {}
    public record PolicyChange(@NotNull Boolean allowed,@PositiveOrZero long expectedRevision,@NotBlank @Size(max=500) String reason) {}
    public record Transfer(UUID id,UUID requestId,UUID membershipId,UUID organizationId,UUID originBranchId,
                           UUID destinationBranchId,String status,String reason,String decisionReason,
                           Instant requestedAt,Instant decidedAt,String memberName,String originBranchName,
                           String destinationBranchName,String planName) {
        public Transfer(UUID id,UUID requestId,UUID membershipId,UUID organizationId,UUID originBranchId,UUID destinationBranchId,
                        String status,String reason,String decisionReason,Instant requestedAt,Instant decidedAt) {
            this(id,requestId,membershipId,organizationId,originBranchId,destinationBranchId,status,reason,decisionReason,requestedAt,decidedAt,null,null,null,null);
        }
    }
}
