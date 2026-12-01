package com.gymvip.model;

import java.util.UUID;

/** Persistence projection used to authorize membership operations on a client. */
public record MembershipClientScope(UUID organizationId, UUID branchId) {}
