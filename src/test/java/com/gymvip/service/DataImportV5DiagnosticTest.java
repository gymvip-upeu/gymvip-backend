package com.gymvip.service;

import com.gymvip.validator.DataImportRowValidation.FieldValidationException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DataImportV5DiagnosticTest {
    @Test void waitingIsAnExplicitDependencyInsteadOfAFormatError() {
        var issue=DataImportDiagnostics.forState("PENDING_APPROVAL","La empresa requiere aprobación.");
        assertEquals("COMPANY_APPROVAL_REQUIRED",issue.code());
        assertEquals("COMPANY_APPROVAL",issue.dependencyType());
        assertFalse(issue.requiredAction().isBlank());
        assertEquals("TRAINER_ACTIVATION_REQUIRED",DataImportDiagnostics.forState("PENDING_TRAINER","Esperando entrenador").code());
    }
    @Test void typedCountryFailureRetainsFieldAndCode() {
        var issue=DataImportDiagnostics.forError(new FieldValidationException("pais","INVALID_COUNTRY_CODE","País desconocido",null));
        assertEquals("pais",issue.field());
        assertEquals("INVALID_COUNTRY_CODE",issue.code());
        assertEquals("NONE",issue.dependencyType());
    }
}
