package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.features.reporting.application.DataImportPolicy;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DataImportPolicyTest {
    final UUID a=UUID.randomUUID(),b=UUID.randomUUID(),branch=UUID.randomUUID();
    Account actor(String role) { var actor=new Account(UUID.randomUUID(),"actor@example.test","irrelevant",Set.of(role),"ACTIVO",false); actor.setOrganizationId(a);actor.setPrimaryBranchId(branch);return actor; }
    @Test void companyCannotSelectAnotherCompanyOrResolveItsRows() {
        assertThrows(RuntimeException.class,()->DataImportPolicy.scope(actor("ADMIN_EMPRESA"),b,null));
        var scope=DataImportPolicy.scope(actor("ADMIN_EMPRESA"),a,null);
        assertDoesNotThrow(()->scope.requireOrganization(a));
        assertThrows(RuntimeException.class,()->scope.requireOrganization(b));
    }
    @Test void branchManagerCannotSelectAnotherBranchOrChangeCompanyRecords() {
        var manager=actor("GERENTE_SEDE");var scope=DataImportPolicy.scope(manager,null,null);
        assertThrows(RuntimeException.class,()->DataImportPolicy.scope(manager,a,UUID.randomUUID()));
        assertThrows(RuntimeException.class,scope::requireCompanyWrite);
        assertThrows(RuntimeException.class,()->scope.requireBranch(a,UUID.randomUUID()));
        assertDoesNotThrow(()->scope.requireBranch(a,branch));
    }
    @Test void platformCanResolveMultipleCompaniesButAnExplicitSelectionRestrictsIt() {
        var global=DataImportPolicy.scope(actor("SUPER_ADMIN"),null,null);
        assertDoesNotThrow(()->global.requireOrganization(a));assertDoesNotThrow(()->global.requireOrganization(b));
        assertThrows(RuntimeException.class,()->DataImportPolicy.scope(actor("SUPER_ADMIN"),a,null).requireOrganization(b));
    }
    @Test void importNeverDelegatesPlatformOrCompanyAdministratorRoles() {
        assertFalse(DataImportPolicy.canImportRole(actor("SUPER_ADMIN"),"SUPER_ADMIN"));
        assertFalse(DataImportPolicy.canImportRole(actor("SUPER_ADMIN"),"ADMIN_EMPRESA"));
        assertFalse(DataImportPolicy.canImportRole(actor("GERENTE_SEDE"),"GERENTE_GENERAL"));
        assertTrue(DataImportPolicy.canImportRole(actor("GERENTE_SEDE"),"RECEPCION"));
    }
}
