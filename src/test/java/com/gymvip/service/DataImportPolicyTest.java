package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.model.DataImportPolicy;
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
    @Test void missingOrganizationNeverFallsBackToTheHistoricalCompanyWithoutResolvedEvidence(){
        Account legacy=actor("ADMIN");legacy.setOrganizationId(null);
        assertThrows(org.springframework.security.access.AccessDeniedException.class,()->DataImportPolicy.scope(legacy,null,null));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,()->DataImportPolicy.scope(legacy,com.gymvip.security.TenantScopeResolver.DEFAULT_ORG_ID,null));
        assertEquals(a,DataImportPolicy.scope(legacy,a,null,"EMPRESA",a).organizationId());
        assertThrows(org.springframework.security.access.AccessDeniedException.class,()->DataImportPolicy.scope(legacy,b,null,"EMPRESA",a));
        Account root=actor("SUPER_ADMIN");root.setOrganizationId(null);root.setPrimaryBranchId(null);
        assertEquals(DataImportPolicy.Kind.GLOBAL_MULTIEMPRESA,DataImportPolicy.scope(root,null,null,"GLOBAL_MULTIEMPRESA").kind());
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
    @Test void choosingASiteRestrictsCompanyWritesEvenForPlatformAndCompanyAdministrators() {
        for (String role : List.of("SUPER_ADMIN", "ADMIN_EMPRESA", "GERENTE_GENERAL")) {
            var scope=DataImportPolicy.scope(actor(role),a,branch);
            assertThrows(org.springframework.security.access.AccessDeniedException.class,scope::requireCompanyWrite,role);
            assertDoesNotThrow(()->scope.requireBranch(a,branch));
        }
    }
    @Test void importNeverDelegatesPlatformOrCompanyAdministratorRoles() {
        assertFalse(DataImportPolicy.canImportRole(actor("SUPER_ADMIN"),"SUPER_ADMIN"));
        assertFalse(DataImportPolicy.canImportRole(actor("SUPER_ADMIN"),"ADMIN_EMPRESA"));
        assertFalse(DataImportPolicy.canImportRole(actor("GERENTE_SEDE"),"GERENTE_GENERAL"));
        assertTrue(DataImportPolicy.canImportRole(actor("GERENTE_SEDE"),"RECEPCION"));
    }
    @Test void globalRequiresActualPlatformRoleAndRejectsClientSelectedIds() {
        assertEquals(DataImportPolicy.Kind.GLOBAL_MULTIEMPRESA,DataImportPolicy.scope(actor("SUPER_ADMIN"),null,null,"GLOBAL_MULTIEMPRESA").kind());
        for(String role:List.of("ADMIN_EMPRESA","GERENTE_SEDE","SOPORTE_PLATAFORMA")) {
            assertThrows(org.springframework.security.access.AccessDeniedException.class,
                    ()->DataImportPolicy.scope(actor(role),null,null,"GLOBAL_MULTIEMPRESA"));
        }
        assertThrows(IllegalArgumentException.class,()->DataImportPolicy.scope(actor("SUPER_ADMIN"),a,null,"GLOBAL_MULTIEMPRESA"));
        assertThrows(IllegalArgumentException.class,()->DataImportPolicy.scope(actor("SUPER_ADMIN"),null,null,"EMPRESA"));
    }
}
