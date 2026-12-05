package com.gymvip.dto;

import java.util.List;
import java.math.BigDecimal;

/** Explicit allowlist: no account IDs, contact, identity documents or private notes. */
public final class DataExportDtos {
    private DataExportDtos() {}
    public record Member(String memberCode,String firstName,String lastName,String status,
                         String organizationCode,String organizationName,String branchCode,String branchName) {}
    public record MemberPage(String scope,int page,int size,long totalElements,int totalPages,
                             boolean hasNext,boolean capped,List<Member> items) {}
    public record Staff(String firstName,String lastName,String status,List<String> roles,
                        String organizationCode,String organizationName,String branchCode,String branchName) {}
    public record Inventory(String name,String brand,String category,String presentation,int stockAvailable,
                            int minStockThreshold,BigDecimal pricePen,String organizationCode,String organizationName,
                            String branchCode,String branchName) {}
    public record Asset(String assetCode,String name,String category,String brand,String operationalStatus,
                        String organizationCode,String organizationName,String branchCode,String branchName) {}
    public record Kardex(String name,String movementType,int quantityDelta,int stockAfter,java.time.Instant createdAtUtc,
                         String organizationCode,String organizationName,String branchCode,String branchName) {}
    public record Page<T>(String scope,int page,int size,long totalElements,int totalPages,
                          boolean hasNext,boolean capped,List<T> items) {}
}
