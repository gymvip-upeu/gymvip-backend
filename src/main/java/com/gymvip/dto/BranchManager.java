package com.gymvip.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;

public final class BranchManager {
    private BranchManager() {}

    public record Candidate(UUID accountId,String name,String email) {
        @Override public String toString() { return "Candidate[branch manager]"; }
    }
    public record View(UUID branchId,UUID organizationId,String status,Candidate manager,List<Candidate> candidates,long revision) {}
    public record Change(@NotNull UUID managerAccountId,@NotNull @Min(0) Long expectedRevision) {}
}
