package com.gymvip.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

public record MembershipQuoteResponse(UUID clientId, UUID planId, UUID membershipId,
        UUID planVersionId, String planName, String benefits, BigDecimal pricePen,
        LocalDate currentEndExclusive, LocalDate startDate, LocalDate lastIncludedDate,
        LocalDate endExclusive, String timezone, String policy, String fingerprint, BigDecimal listedPricePen, BigDecimal discountPen, UUID groupEnrollmentId,
        com.gymvip.model.PlanAccessTerms accessTerms) {
    public MembershipQuoteResponse(UUID clientId,UUID planId,UUID membershipId,UUID planVersionId,String planName,String benefits,BigDecimal pricePen,
                                   LocalDate currentEndExclusive,LocalDate startDate,LocalDate lastIncludedDate,LocalDate endExclusive,String timezone,String policy,
                                   String fingerprint,BigDecimal listedPricePen,BigDecimal discountPen,UUID groupEnrollmentId) {
        this(clientId,planId,membershipId,planVersionId,planName,benefits,pricePen,currentEndExclusive,startDate,lastIncludedDate,endExclusive,
                timezone,policy,fingerprint,listedPricePen,discountPen,groupEnrollmentId,com.gymvip.model.PlanAccessTerms.individual());
    }
}
