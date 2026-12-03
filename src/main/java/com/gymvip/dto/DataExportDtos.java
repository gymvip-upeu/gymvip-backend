package com.gymvip.dto;

import java.util.List;

/** Explicit allowlist: no account IDs, contact, identity documents or private notes. */
public final class DataExportDtos {
    private DataExportDtos() {}
    public record Member(String memberCode,String firstName,String lastName,String status,
                         String organizationCode,String organizationName,String branchCode,String branchName) {}
    public record MemberPage(String scope,int page,int size,long totalElements,int totalPages,
                             boolean hasNext,boolean capped,List<Member> items) {}
}
