package com.gymvip;

import com.gymvip.model.PlanAccessTerms;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CorporatePlanTermsTest {
    @Test void corporateHasNominatedPlacesWithoutGrantingThePayerAutomaticAccess() {
        var mode = PlanAccessTerms.Mode.valueOf("CORPORATE");
        assertEquals(1, new PlanAccessTerms(mode, 1, null).maxMembers());
        assertEquals(200, new PlanAccessTerms(mode, 200, null).maxMembers());
        assertTrue(new PlanAccessTerms(mode, 10, null).description().contains("nominad"));
        assertThrows(IllegalArgumentException.class, () -> new PlanAccessTerms(mode, 0, null));
        assertThrows(IllegalArgumentException.class, () -> new PlanAccessTerms(mode, 201, null));
        assertThrows(IllegalArgumentException.class, () -> new PlanAccessTerms(mode, 10, 5));
    }
    @Test void corporateDoesNotRelaxFamilyOrIndividualTerms() {
        assertThrows(IllegalArgumentException.class, () -> new PlanAccessTerms(PlanAccessTerms.Mode.FAMILY, 21, null));
        assertThrows(IllegalArgumentException.class, () -> new PlanAccessTerms(PlanAccessTerms.Mode.INDIVIDUAL, 2, null));
    }
}
