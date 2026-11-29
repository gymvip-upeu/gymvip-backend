package com.gymvip.features.members.dto;

import java.time.LocalDateTime;
import java.util.UUID;

public record ClientChangeResponse(UUID changeId, UUID clientId, String actor,
        String field, String before, String after, LocalDateTime changedAtUtc) {}
