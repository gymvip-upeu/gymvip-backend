package com.gymvip.security;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SuperAdminPermissionCoverageTest {
    @Test void platformAdministratorCoversEveryStaffManagementPermissionWithoutWildcard(){
        Set<String> expected=new HashSet<>();
        for(var role:PermissionCatalog.allRoleDefinitions())if(!role.level().equals("CLIENT"))expected.addAll(role.defaultPermissions());
        var actual=PermissionCatalog.resolvePermissions(List.of("SUPER_ADMIN"));
        assertTrue(actual.containsAll(expected));assertFalse(actual.contains("*"));
        for(String role:List.of("ADMIN_EMPRESA","GERENTE_SEDE","RECEPCION","ENTRENADOR","CLIENTE","SOPORTE_PLATAFORMA")){
            var permissions=PermissionCatalog.resolvePermissions(List.of(role));
            assertFalse(permissions.contains("integrations.read"));assertFalse(permissions.contains("security.permissions.manage"));
        }
    }
}
