package com.gymvip.dto;

import java.util.UUID;

/** Family-beneficiary search result exposed by the membership access API. */
public record MembershipAccessCandidateDto(UUID id, String name, String code) { }
