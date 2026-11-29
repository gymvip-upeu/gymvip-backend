package com.gymvip.enterprise;

import com.gymvip.entity.Account;
import com.gymvip.features.supplements.application.SupplementStockService;
import com.gymvip.features.supplements.dto.SupplementStockDtos.StockMovementDto;
import com.gymvip.features.supplements.dto.SupplementStockDtos.StockMovementRequest;
import com.gymvip.exception.ConflictException;
import java.time.Instant;
import com.gymvip.security.TenantScopeResolver;
import com.gymvip.features.reporting.application.AuditService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import java.math.BigDecimal;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EnterpriseOperationsTest {

    private static Account mockAdmin() {
        Account a = new Account();
        a.setId(UUID.randomUUID());
        a.setEmail("admin@vipcenterfit.pe");
        a.setRoles(Set.of("ADMIN"));
        a.setOrganizationId(TenantScopeResolver.DEFAULT_ORG_ID);
        a.setPrimaryBranchId(TenantScopeResolver.DEFAULT_BRANCH_ID);
        return a;
    }

    @Test
    void adjustInventoryRejectsNegativeStockAndLogsMovementOnValidDelta() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TenantScopeResolver scope = mock(TenantScopeResolver.class);
        AuditService audit = mock(AuditService.class);
        Account actor = mockAdmin();
        UUID branchId = TenantScopeResolver.DEFAULT_BRANCH_ID;
        UUID suppId = UUID.randomUUID();

        when(scope.resolveActor(any())).thenReturn(actor);
        when(scope.effectiveBranchId(eq(actor), isNull())).thenReturn(branchId);

        SupplementStockService stock = mock(SupplementStockService.class);
        EnterpriseOperationsController ctrl = new EnterpriseOperationsController(jdbc, scope, audit, stock);
        var auth = new UsernamePasswordAuthenticationToken("admin@vipcenterfit.pe", null);

        when(stock.productBranch(suppId)).thenReturn(branchId);
        when(stock.recordMovement(eq(suppId), any(), eq(actor.getEmail())))
                .thenThrow(new ConflictException("Stock insuficiente"));

        var badReq = new EnterpriseOperationsController.InventoryAdjustRequest(null, suppId, "SALIDA", -5, "Muestra");
        assertThrows(ConflictException.class, () -> ctrl.adjustInventory(badReq, auth));

        when(stock.recordMovement(eq(suppId), any(), eq(actor.getEmail())))
                .thenReturn(new StockMovementDto(UUID.randomUUID(), suppId, "ENTRADA", 10, 3, 13, "Reposición", actor.getEmail(), Instant.now()));
        // El mismo saldo canónico alimenta tienda, carrito y compras.
        var okReq = new EnterpriseOperationsController.InventoryAdjustRequest(null, suppId, "INGRESO", 10, "Reposición");
        var resp = ctrl.adjustInventory(okReq, auth);
        assertEquals(200, resp.getStatusCode().value());
        assertEquals(13, resp.getBody().get("stockAfter"));
        verify(jdbc).update(contains("INSERT INTO inventory_movements"), any(), eq(branchId), eq(suppId), eq("INGRESO"), eq(10), eq(13), eq("Reposición"), eq("admin@vipcenterfit.pe"));
    }

    @Test
    void cashRegisterPreventsDoubleOpenAndComputesExpectedBalanceOnMovementsAndClose() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TenantScopeResolver scope = mock(TenantScopeResolver.class);
        AuditService audit = mock(AuditService.class);
        Account actor = mockAdmin();
        UUID branchId = TenantScopeResolver.DEFAULT_BRANCH_ID;
        UUID cashId = UUID.randomUUID();

        when(scope.resolveActor(any())).thenReturn(actor);
        when(scope.effectiveBranchId(eq(actor), isNull())).thenReturn(branchId);
        when(scope.effectiveBranchId(eq(actor), eq(branchId))).thenReturn(branchId);
        when(scope.effectiveOrganizationId(eq(actor), isNull())).thenReturn(TenantScopeResolver.DEFAULT_ORG_ID);

        SupplementStockService stock = mock(SupplementStockService.class);
        EnterpriseOperationsController ctrl = new EnterpriseOperationsController(jdbc, scope, audit, stock);
        var auth = new UsernamePasswordAuthenticationToken("admin@vipcenterfit.pe", null);

        when(jdbc.queryForObject(contains("FROM cash_registers WHERE branch_id"), eq(Integer.class), eq(branchId)))
                .thenReturn(0);
        var openResp = ctrl.openCashRegister(new EnterpriseOperationsController.OpenCashRequest(null, new BigDecimal("200.00"), "Turno mañana"), auth);
        assertEquals(201, openResp.getStatusCode().value());

        when(jdbc.queryForList(contains("FROM cash_registers WHERE id"), eq(cashId)))
                .thenReturn(List.of(Map.of(
                        "branch_id", branchId,
                        "status", "ABIERTA",
                        "expected_closing_pen", new BigDecimal("200.00")
                )));
        var movResp = ctrl.recordCashMovement(cashId, new EnterpriseOperationsController.CashMovementRequest(
                "INGRESO", "EFECTIVO", new BigDecimal("50.00"), "Venta agua mineral"), auth);
        assertEquals(201, movResp.getStatusCode().value());
        assertEquals(new BigDecimal("250.00"), movResp.getBody().get("expectedClosingPen"));

        var closeResp = ctrl.closeCashRegister(cashId, Map.of("declaredClosingPen", new BigDecimal("250.00")), auth);
        assertEquals(200, closeResp.getStatusCode().value());
        assertEquals("CERRADA", closeResp.getBody().get("status"));
    }

    @Test
    void createSupplierValidatesElevenDigitRucAndLoyaltyRequiresOptIn() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TenantScopeResolver scope = mock(TenantScopeResolver.class);
        AuditService audit = mock(AuditService.class);
        Account actor = mockAdmin();
        when(scope.resolveActor(any())).thenReturn(actor);
        when(scope.effectiveOrganizationId(eq(actor), isNull())).thenReturn(TenantScopeResolver.DEFAULT_ORG_ID);

        SupplementStockService stock = mock(SupplementStockService.class);
        EnterpriseOperationsController ctrl = new EnterpriseOperationsController(jdbc, scope, audit, stock);
        var auth = new UsernamePasswordAuthenticationToken("admin@vipcenterfit.pe", null);

        var badSupplier = ctrl.createSupplier(new EnterpriseOperationsController.CreateSupplierRequest(
                "123", "Proveedor X", "SUPLEMENTOS", null, null, null), auth);
        assertEquals(400, badSupplier.getStatusCode().value());

        var okSupplier = ctrl.createSupplier(new EnterpriseOperationsController.CreateSupplierRequest(
                "20601234567", "NutriPeru SAC", "SUPLEMENTOS", "Carlos", "999111222", "ventas@nutri.pe"), auth);
        assertEquals(201, okSupplier.getStatusCode().value());

        UUID clientId = UUID.randomUUID();
        UUID branchId = TenantScopeResolver.DEFAULT_BRANCH_ID;
        UUID orgId = TenantScopeResolver.DEFAULT_ORG_ID;
        when(scope.effectiveBranchId(eq(actor), eq(branchId))).thenReturn(branchId);
        when(scope.effectiveOrganizationId(eq(actor), eq(orgId))).thenReturn(orgId);
        when(jdbc.queryForList(contains("FROM clients c LEFT JOIN branches b"), eq(clientId)))
                .thenReturn(List.of(Map.of("branch_id", branchId, "organization_id", orgId)));

        when(jdbc.queryForList(contains("FROM loyalty_balances"), eq(clientId)))
                .thenReturn(List.of(Map.of("enrolled", false, "points_balance", 0, "lifetime_points", 0)));
        var rejectedPts = ctrl.recordLoyaltyPoints(clientId, Map.of("pointsDelta", 50, "reason", "Bono"), auth);
        assertEquals(400, rejectedPts.getStatusCode().value());

        when(jdbc.queryForList(contains("FROM loyalty_balances"), eq(clientId)))
                .thenReturn(List.of(Map.of("enrolled", true, "points_balance", 480, "lifetime_points", 480)));
        var okPts = ctrl.recordLoyaltyPoints(clientId, Map.of("pointsDelta", 30, "reason", "Asistencia mensual"), auth);
        assertEquals(200, okPts.getStatusCode().value());
        assertEquals(510, okPts.getBody().get("pointsBalance"));
        assertEquals("ORO", okPts.getBody().get("tierLevel"));

        // Cross-tenant asset status mutation must be rejected by TenantScopeResolver
        UUID foreignAssetId = UUID.randomUUID();
        UUID foreignOrgId = UUID.randomUUID();
        UUID foreignBranchId = UUID.randomUUID();
        when(jdbc.queryForList(contains("FROM gym_equipment_assets WHERE id = ?"), eq(foreignAssetId)))
                .thenReturn(List.of(Map.of("organization_id", foreignOrgId, "branch_id", foreignBranchId)));
        when(scope.effectiveOrganizationId(eq(actor), eq(foreignOrgId)))
                .thenThrow(new org.springframework.security.access.AccessDeniedException("Cross-tenant denied"));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> ctrl.updateAssetStatus(foreignAssetId, Map.of("operationalStatus", "BAJA"), auth));
    }

    @Test void purchaseReceiptUpdatesCanonicalStockOnlyOnce() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TenantScopeResolver scope = mock(TenantScopeResolver.class);
        SupplementStockService stock = mock(SupplementStockService.class);
        Account actor = mockAdmin(); UUID branch=actor.getPrimaryBranchId(), product=UUID.randomUUID(), order=UUID.randomUUID();
        when(scope.resolveActor(any())).thenReturn(actor);
        when(scope.effectiveBranchId(actor,branch)).thenReturn(branch);
        when(stock.productBranch(product)).thenReturn(branch);
        when(jdbc.queryForList(contains("FROM purchase_orders"),eq(order)))
            .thenReturn(List.of(Map.of("branch_id",branch,"status","APROBADA","order_number","OC-TEST")),
                        List.of(Map.of("branch_id",branch,"status","RECIBIDA","order_number","OC-TEST")));
        when(jdbc.queryForList(contains("FROM purchase_order_items"),eq(order)))
            .thenReturn(List.of(Map.of("supplement_id",product,"quantity",4)));
        when(stock.recordMovement(eq(product),any(),eq(actor.getEmail())))
            .thenReturn(new StockMovementDto(UUID.randomUUID(),product,"ENTRADA",4,1,5,"Recepción OC-TEST",actor.getEmail(),Instant.now()));
        var controller=new EnterpriseOperationsController(jdbc,scope,mock(AuditService.class),stock);
        var auth=new UsernamePasswordAuthenticationToken(actor.getEmail(),null);
        assertEquals(200,controller.receivePurchaseOrder(order,auth).getStatusCode().value());
        assertEquals(200,controller.receivePurchaseOrder(order,auth).getStatusCode().value());
        verify(stock,times(1)).recordMovement(eq(product),eq(new StockMovementRequest("ENTRADA",4,"Recepción OC-TEST")),eq(actor.getEmail()));
    }

    @Test void adjustmentCannotTouchProductFromAnotherBranch() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class); TenantScopeResolver scope=mock(TenantScopeResolver.class);
        SupplementStockService stock=mock(SupplementStockService.class); Account actor=mockAdmin(); UUID product=UUID.randomUUID();
        when(scope.resolveActor(any())).thenReturn(actor);
        when(scope.effectiveBranchId(actor,null)).thenReturn(actor.getPrimaryBranchId());
        when(stock.productBranch(product)).thenReturn(UUID.randomUUID());
        var controller=new EnterpriseOperationsController(jdbc,scope,mock(AuditService.class),stock);
        assertThrows(org.springframework.security.access.AccessDeniedException.class,()->controller.adjustInventory(
            new EnterpriseOperationsController.InventoryAdjustRequest(null,product,"INGRESO",2,"Reposición"),
            new UsernamePasswordAuthenticationToken(actor.getEmail(),null)));
        verify(stock,never()).recordMovement(any(),any(),any());
    }

    @Test void platformCashRegisterBelongsToTheSelectedBranchCompany() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class); TenantScopeResolver scope=mock(TenantScopeResolver.class);
        Account actor=mockAdmin(); actor.setRoles(Set.of("SUPER_ADMIN"));
        UUID branch=UUID.randomUUID(), company=UUID.randomUUID();
        when(scope.resolveActor(any())).thenReturn(actor);
        when(scope.isGlobalPlatformRole(actor)).thenReturn(true);
        when(scope.effectiveBranchId(actor,branch)).thenReturn(branch);
        when(jdbc.queryForObject(contains("FROM branches"),eq(UUID.class),eq(branch))).thenReturn(company);
        var controller=new EnterpriseOperationsController(jdbc,scope,mock(AuditService.class),mock(SupplementStockService.class));
        controller.openCashRegister(new EnterpriseOperationsController.OpenCashRequest(branch,BigDecimal.TEN,"Inicio"),
            new UsernamePasswordAuthenticationToken(actor.getEmail(),null));
        verify(jdbc).update(contains("INSERT INTO cash_registers"),any(),eq(company),eq(branch),eq(actor.getEmail()),
            eq(BigDecimal.TEN),eq(BigDecimal.TEN),eq("Inicio"));
    }

    @Test void platformCannotMixPurchaseBranchAndSupplierCompanies() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class); TenantScopeResolver scope=mock(TenantScopeResolver.class);
        Account actor=mockAdmin(); actor.setRoles(Set.of("SUPER_ADMIN")); UUID branch=UUID.randomUUID(), supplier=UUID.randomUUID();
        when(scope.resolveActor(any())).thenReturn(actor);
        when(scope.isGlobalPlatformRole(actor)).thenReturn(true);
        when(scope.effectiveBranchId(actor,branch)).thenReturn(branch);
        when(jdbc.queryForObject(contains("FROM branches"),eq(UUID.class),eq(branch))).thenReturn(UUID.randomUUID());
        when(jdbc.queryForList(contains("FROM suppliers"),eq(supplier)))
            .thenReturn(List.of(Map.of("organization_id",UUID.randomUUID())));
        var controller=new EnterpriseOperationsController(jdbc,scope,mock(AuditService.class),mock(SupplementStockService.class));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,()->controller.createPurchaseOrder(
            new EnterpriseOperationsController.CreatePurchaseOrderRequest(branch,supplier,"Compra",List.of(
                new EnterpriseOperationsController.PurchaseOrderItemInput(null,"Insumo",1,BigDecimal.TEN))),
            new UsernamePasswordAuthenticationToken(actor.getEmail(),null)));
        verify(jdbc,never()).update(contains("INSERT INTO purchase_orders"),any(Object[].class));
    }

    @Test void platformSuppliersRequireExplicitCompanyContext() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class); TenantScopeResolver scope=mock(TenantScopeResolver.class);
        Account actor=mockAdmin(); actor.setRoles(Set.of("SUPER_ADMIN")); UUID company=UUID.randomUUID();
        when(scope.resolveActor(any())).thenReturn(actor); when(scope.isGlobalPlatformRole(actor)).thenReturn(true);
        when(scope.effectiveOrganizationId(actor,company)).thenReturn(company);
        when(jdbc.queryForObject(contains("FROM organizations"),eq(Boolean.class),eq(company))).thenReturn(true);
        var controller=new EnterpriseOperationsController(jdbc,scope,mock(AuditService.class),mock(SupplementStockService.class));
        var request=new EnterpriseOperationsController.CreateSupplierRequest("20100070970","Proveedor validado",null,null,null,null);
        var auth=new UsernamePasswordAuthenticationToken(actor.getEmail(),null);
        assertThrows(IllegalArgumentException.class,()->controller.createSupplier(request,auth));
        assertEquals(201,controller.createSupplier(request,auth,company).getStatusCode().value());
        verify(jdbc).update(contains("INSERT INTO suppliers"),any(),eq(company),eq("20100070970"),eq("Proveedor validado"),eq("SUPLEMENTOS"),isNull(),isNull(),isNull());
    }

    @Test void platformStaffReadNeverDefaultsToAllCompanies() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class); TenantScopeResolver scope=mock(TenantScopeResolver.class);
        Account actor=mockAdmin(); actor.setRoles(Set.of("SUPER_ADMIN"));
        when(scope.resolveActor(any())).thenReturn(actor); when(scope.isGlobalPlatformRole(actor)).thenReturn(true);
        var controller=new EnterpriseOperationsController(jdbc,scope,mock(AuditService.class),mock(SupplementStockService.class));
        assertThrows(IllegalArgumentException.class,()->controller.listStaffProfiles(
            new UsernamePasswordAuthenticationToken(actor.getEmail(),null),null));
        verifyNoInteractions(jdbc);
    }
}
