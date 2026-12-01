package com.gymvip.service;

import com.gymvip.dto.MembershipQuoteRequest;
import com.gymvip.dto.MembershipSaleRequest;
import com.gymvip.dto.MembershipQuoteResponse;
import com.gymvip.dto.MembershipSaleResponse;
import java.util.*;

public interface MembershipService {
    MembershipQuoteResponse quote(MembershipQuoteRequest request);
    MembershipSaleResponse sell(MembershipSaleRequest request, String key, String actor);
    List<MembershipSaleResponse> history(UUID client);
    List<String> paymentMethods();
}
