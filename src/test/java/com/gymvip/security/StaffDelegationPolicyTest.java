package com.gymvip.security;

import com.gymvip.entity.Account;
import org.junit.jupiter.api.Test;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class StaffDelegationPolicyTest {
    private Account actor(String role) {
        Account account=new Account(); account.setRoles(Set.of(role)); return account;
    }
    @Test void platformAdministratorMayDelegateCompanyAdministrationButNotPlatformRoles() {
        assertTrue(StaffAccessPolicy.canDelegate(actor("SUPER_ADMIN"),"ADMIN_EMPRESA"));
        assertTrue(StaffAccessPolicy.canDelegate(actor("SUPER_ADMIN"),"RECEPCION"));
        assertFalse(StaffAccessPolicy.canDelegate(actor("SUPER_ADMIN"),"SUPER_ADMIN"));
        assertFalse(StaffAccessPolicy.canDelegate(actor("SUPER_ADMIN"),"SOPORTE_PLATAFORMA"));
    }
    @Test void companyAdministratorCannotDelegatePeerOrPlatformAdministration() {
        assertFalse(StaffAccessPolicy.canDelegate(actor("ADMIN_EMPRESA"),"ADMIN_EMPRESA"));
        assertFalse(StaffAccessPolicy.canDelegate(actor("ADMIN_EMPRESA"),"SUPER_ADMIN"));
        assertFalse(StaffAccessPolicy.canDelegate(actor("ADMIN_EMPRESA"),"SOPORTE_PLATAFORMA"));
        assertTrue(StaffAccessPolicy.canDelegate(actor("ADMIN_EMPRESA"),"GERENTE_GENERAL"));
    }
}
