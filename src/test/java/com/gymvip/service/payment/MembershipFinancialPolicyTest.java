package com.gymvip.service.payment;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.exception.ConflictException;
import com.gymvip.features.payments.application.MembershipFinancialService;
import com.gymvip.features.organization.application.CommercialChangeService;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
class MembershipFinancialPolicyTest {
    @Test void collectionRequiresRealEvidenceAndRejectsFutureDates() {
        var now=Instant.parse("2026-11-29T00:00:00Z");
        assertThrows(IllegalArgumentException.class,()->com.gymvip.features.payments.application.CommissionCollectionService.validate(
            new com.gymvip.features.payments.application.CommissionCollectionService.Evidence(UUID.randomUUID(),BigDecimal.TEN,"ref",now,null),now));
        assertThrows(IllegalArgumentException.class,()->com.gymvip.features.payments.application.CommissionCollectionService.validate(
            new com.gymvip.features.payments.application.CommissionCollectionService.Evidence(UUID.randomUUID(),BigDecimal.TEN,"bank-12345",now.plusSeconds(1),null),now));
        assertDoesNotThrow(()->com.gymvip.features.payments.application.CommissionCollectionService.validate(
            new com.gymvip.features.payments.application.CommissionCollectionService.Evidence(UUID.randomUUID(),BigDecimal.TEN,"bank-12345",now,null),now));
    }
    @Test void commissionUsesAmountAfterDiscountAndKeepsGatewaySeparate() {
        var result=MembershipFinancialService.calculate(new BigDecimal("100.00"),new BigDecimal("80.00"),new BigDecimal("0.03"),new BigDecimal("2.50"));
        assertEquals(new BigDecimal("20.00"),result.discount());
        assertEquals(new BigDecimal("2.40"),result.commission());
        assertEquals(new BigDecimal("75.10"),result.net());
    }
    @Test void missingAcceptedTermsOrUnverifiedGatewayNeverInventsCosts() {
        var noTerms=MembershipFinancialService.calculate(new BigDecimal("100"),new BigDecimal("100"),null,BigDecimal.ZERO);
        assertNull(noTerms.commission());
        assertNull(noTerms.net());
        var noFee=MembershipFinancialService.calculate(new BigDecimal("100"),new BigDecimal("100"),new BigDecimal("0.03"),null);
        assertNull(noFee.net());
    }
    @Test void cumulativeRefundRoundingReturnsExactlyTheOriginalCommission() {
        var commission=new BigDecimal("2.00");
        var charged=new BigDecimal("3.00");
        var first=MembershipFinancialService.proportionalReversal(commission,BigDecimal.ONE,charged);
        var second=MembershipFinancialService.proportionalReversal(commission,new BigDecimal("2.00"),charged).subtract(first);
        var third=MembershipFinancialService.proportionalReversal(commission,charged,charged).subtract(first).subtract(second);
        assertEquals(commission,first.add(second).add(third));
    }
    @Test void rejectsCostsAbovePaidAndInvalidCommercialDates() {
        assertThrows(IllegalArgumentException.class,()->MembershipFinancialService.calculate(BigDecimal.TEN,BigDecimal.TEN,BigDecimal.ONE,new BigDecimal("11.00")));
        Instant now=Instant.parse("2026-11-29T00:00:00Z");
        assertThrows(IllegalArgumentException.class,()->CommercialChangeService.validate(
            new CommercialChangeService.Proposal(UUID.randomUUID(),"Motivo válido","Condiciones comerciales completas",new BigDecimal("0.03"),1,1,now),now));
        assertDoesNotThrow(()->CommercialChangeService.validate(
            new CommercialChangeService.Proposal(UUID.randomUUID(),"Motivo válido","Condiciones comerciales completas",new BigDecimal("0.03"),1,1,now.plusSeconds(3600)),now));
    }
    @Test void digitalRefundRequiresMatchingAuthoritativeCharge() throws Exception {
        var json=new ObjectMapper();
        var wrong=json.readTree("{\"id\":\"chr_other\",\"amount\":1000,\"currency_code\":\"PEN\"}");
        assertThrows(ConflictException.class,()->MembershipFinancialService.validateVerifiedCharge("chr_expected",BigDecimal.TEN,wrong));
        var right=json.readTree("{\"id\":\"chr_expected\",\"amount\":1000,\"currency_code\":\"PEN\"}");
        assertDoesNotThrow(()->MembershipFinancialService.validateVerifiedCharge("chr_expected",BigDecimal.TEN,right));
        var fractional=json.readTree("{\"id\":\"chr_expected\",\"amount\":1000.1,\"currency_code\":\"PEN\"}");
        assertThrows(ConflictException.class,()->MembershipFinancialService.validateVerifiedCharge("chr_expected",BigDecimal.TEN,fractional));
    }
}
