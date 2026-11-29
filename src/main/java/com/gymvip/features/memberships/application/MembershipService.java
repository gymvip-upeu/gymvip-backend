package com.gymvip.features.memberships.application;

import com.gymvip.features.memberships.dto.MembershipQuoteRequest;
import com.gymvip.features.memberships.dto.MembershipSaleRequest;
import com.gymvip.features.memberships.dto.MembershipQuoteResponse;
import com.gymvip.features.memberships.dto.MembershipSaleResponse;
import java.util.*;

public interface MembershipService {
    MembershipQuoteResponse quote(MembershipQuoteRequest request);
    MembershipSaleResponse sell(MembershipSaleRequest request, String key, String actor);
    List<MembershipSaleResponse> history(UUID client);
    List<String> paymentMethods();
}
