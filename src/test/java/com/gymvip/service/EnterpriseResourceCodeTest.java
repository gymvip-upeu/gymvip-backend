package com.gymvip.service;

import java.util.UUID;
import java.util.Set;
import com.gymvip.entity.Account;
import com.gymvip.entity.BranchEntity;
import com.gymvip.controller.EnterpriseController;
import com.gymvip.controller.EnterpriseOperationsController;
import com.gymvip.repository.*;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.access.AccessDeniedException;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EnterpriseResourceCodeTest {
    final UUID id=UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");

    @Test void absentCodeUsesExistingRecordIdAndOnlyOneCase() {
        assertEquals("sede-00112233445566778899aabbccddeeff",EnterpriseResourceCode.BRANCH.resolve(null,id));
        assertEquals("ACT-00112233445566778899AABBCCDDEEFF",EnterpriseResourceCode.ASSET.resolve("  ",id));
    }
    @Test void existingExternalCodeRetainsItsMeaningAndIsBoundedBySchema() {
        assertEquals("lima-03",EnterpriseResourceCode.BRANCH.resolve(" LIMA-03 ",id));
        assertEquals("EXT-M26",EnterpriseResourceCode.ASSET.resolve(" ext-M26 ",id));
        assertThrows(IllegalArgumentException.class,()->EnterpriseResourceCode.ASSET.resolve("a".repeat(61),id));
    }
    @Test void branchEntryPointReturnsItsPersistedCodeAndRequiresAnAuthorizedCompany() {
        var actor=new Account(UUID.randomUUID(),"operator@example.test","hash",Set.of("ADMIN_EMPRESA"),"ACTIVO",false);
        var auth=mock(Authentication.class);
        var scope=mock(TenantScopeResolver.class);
        var orgs=mock(OrganizationRepository.class);
        var branches=mock(BranchRepository.class);
        when(scope.resolveActor(auth)).thenReturn(actor);
        when(scope.operationalScopeForActor(actor,id,null)).thenReturn(new TenantScopeResolver.OperationalScope(id,null));
        when(orgs.existsById(id)).thenReturn(true);
        when(branches.saveAndFlush(any(BranchEntity.class))).thenAnswer(i->i.getArgument(0));
        var controller=new EnterpriseController(orgs,branches,mock(PlanRepository.class),scope,mock(AccountRepository.class));
        var input=new EnterpriseController.CreateBranchRequest(id,null,"Centro","Lima","Lima","Calle",null,null,null,null);
        var result=controller.createBranch(input,auth);
        assertEquals(201,result.getStatusCode().value());
        var branch=result.getBody();
        assertNotNull(branch);
        assertEquals(EnterpriseResourceCode.BRANCH.resolve(null,branch.getId()),branch.getCode());
        when(scope.operationalScopeForActor(actor,id,null)).thenThrow(new AccessDeniedException("Ámbito ajeno"));
        assertThrows(AccessDeniedException.class,()->controller.createBranch(input,auth));
        verify(branches,times(1)).saveAndFlush(any());
    }

    @Test void assetEntryPointReturnsItsPersistedCodeAndChecksBranchScope() {
        var actor=new Account(UUID.randomUUID(),"operator@example.test","hash",Set.of("ADMIN_EMPRESA"),"ACTIVO",false);
        var auth=mock(Authentication.class);
        var jdbc=mock(JdbcTemplate.class);
        var scope=mock(TenantScopeResolver.class);
        UUID org=UUID.randomUUID();
        when(scope.resolveActor(auth)).thenReturn(actor);
        when(scope.effectiveBranchId(actor,id)).thenReturn(id);
        when(scope.effectiveOrganizationId(actor,null)).thenReturn(org);
        var controller=new EnterpriseOperationsController(jdbc,scope,mock(AuditService.class),mock(SupplementStockService.class));
        var input=new EnterpriseOperationsController.CreateAssetRequest(id,null,"Banca",null,null,null,null,null,null);
        var result=controller.createAsset(input,auth);
        assertEquals(201,result.getStatusCode().value());
        UUID asset=(UUID)result.getBody().get("id");
        String code=EnterpriseResourceCode.ASSET.resolve(null,asset);
        assertEquals(code,result.getBody().get("assetCode"));
        verify(jdbc).update(contains("INSERT INTO gym_equipment_assets"),eq(asset),eq(org),eq(id),eq(code),eq("Banca"),
                eq("MUSCULACIÓN"),isNull(),isNull(),isNull(),isNull(),isNull());
        when(scope.effectiveBranchId(actor,id)).thenThrow(new AccessDeniedException("Ámbito ajeno"));
        assertThrows(AccessDeniedException.class,()->controller.createAsset(input,auth));
        verifyNoMoreInteractions(jdbc);
    }
}
