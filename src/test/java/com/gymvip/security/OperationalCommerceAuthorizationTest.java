package com.gymvip.security;

import com.gymvip.controller.AdminOrderController;
import com.gymvip.controller.SupplementStockController;
import com.gymvip.dto.SupplementStockDtos.StockEntryRequest;
import com.gymvip.dto.SupplementStockDtos.StockMovementRequest;
import com.gymvip.service.SupplementOrderService;
import com.gymvip.service.SupplementStockService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real method-security proxies; no Boot configuration, database or provider. */
@SpringJUnitConfig(OperationalCommerceAuthorizationTest.Config.class)
class OperationalCommerceAuthorizationTest {
    private static final UUID ORGANIZATION = UUID.randomUUID();
    private static final UUID BRANCH = UUID.randomUUID();
    private static final UUID PRODUCT = UUID.randomUUID();
    private static final String[] WRITE_PERMISSIONS = {
            "orders.dispatch", "supplements.stock.receive", "supplements.stock.adjust"
    };
    @Autowired AdminOrderController orders;
    @Autowired SupplementStockController stock;
    @Autowired SupplementOrderService orderService;
    @Autowired SupplementStockService stockService;
    @Autowired OrderScopeGuard orderScope;
    @Autowired TenantScopeResolver tenants;

    @BeforeEach void resetMocks() {
        reset(orderService, stockService, orderScope, tenants);
    }

    @AfterEach void clearSession() { SecurityContextHolder.clearContext(); }

    @ParameterizedTest
    @ValueSource(strings = {"SUPER_ADMIN", "SOPORTE_PLATAFORMA"})
    void platformCannotMutateEvenWithExplicitContextAndAllPermissions(String role) {
        rejectWrites(auth(role));
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUPER_ADMIN", "SOPORTE_PLATAFORMA"})
    void platformRoleWinsOverCombinedCorporateAndHistoricalRoles(String role) {
        rejectWrites(auth(role, "ADMIN_EMPRESA", "ADMIN", "GERENTE", "RECEPCION"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN_EMPRESA", "ADMIN", "GERENTE_GENERAL", "GERENTE", "GERENTE_SEDE", "RECEPCION"})
    void authorizedOperatorsKeepScopedWritesAndHistoricalAliases(String role) {
        Authentication session = auth(role);
        when(stockService.productBranch(PRODUCT)).thenReturn(BRANCH);
        assertDoesNotThrow(() -> orders.markReadyForPickup(PRODUCT, session, ORGANIZATION, BRANCH));
        assertDoesNotThrow(() -> orders.deliverOrder("synthetic-ticket", null, session, ORGANIZATION, BRANCH));
        assertDoesNotThrow(() -> orders.cleanupExpiredReservations(ORGANIZATION, BRANCH));
        assertDoesNotThrow(() -> stock.receive(PRODUCT, entry(), session));
        assertDoesNotThrow(() -> stock.recordMovement(PRODUCT, movement(), session));
        verify(orderScope).requireOrder(PRODUCT, ORGANIZATION, BRANCH);
        verify(orderScope).requireToken("synthetic-ticket", ORGANIZATION, BRANCH);
        verify(orderScope).scope(ORGANIZATION, BRANCH);
        verify(orderService).markReadyForPickup(PRODUCT, session.getName());
        verify(orderService).fulfillOrderDelivery("synthetic-ticket", session.getName(), null);
        verify(orderService).releaseExpiredReservations(null);
        verify(stockService).recordEntry(PRODUCT, entry(), session.getName());
        verify(stockService).recordMovement(PRODUCT, movement(), session.getName());
        verify(tenants, times(2)).effectiveBranchId(null, BRANCH);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUPER_ADMIN", "SOPORTE_PLATAFORMA"})
    void platformKeepsAuthorizedScopedQueries(String role) {
        Authentication session = auth(role);
        assertEquals(List.of(), orders.listOrders(null, ORGANIZATION, BRANCH));
        verify(orderScope).ids(null, ORGANIZATION, BRANCH);
        assertDoesNotThrow(() -> stock.listStock(BRANCH, session));
        verify(tenants).effectiveBranchId(null, BRANCH);
        verify(stockService).listBranchStock(null, false);
    }

    @Test void roleWithoutSpecificPermissionsCannotInvokeWrites() {
        Authentication session = setAuthorities("ROLE_ADMIN_EMPRESA");
        rejectWrites(session);
    }

    @Test void unrelatedPermissionDoesNotAuthorizeCommerce() {
        Authentication session = setAuthorities("ROLE_GERENTE", "members.read");
        rejectWrites(session);
    }

    private void rejectWrites(Authentication session) {
        when(stockService.productBranch(PRODUCT)).thenReturn(BRANCH);
        assertAll(
                () -> assertThrows(AccessDeniedException.class,
                        () -> orders.markReadyForPickup(PRODUCT, session, ORGANIZATION, BRANCH)),
                () -> assertThrows(AccessDeniedException.class,
                        () -> orders.deliverOrder("synthetic-ticket", null, session, ORGANIZATION, BRANCH)),
                () -> assertThrows(AccessDeniedException.class,
                        () -> orders.cleanupExpiredReservations(ORGANIZATION, BRANCH)),
                () -> assertThrows(AccessDeniedException.class, () -> stock.receive(PRODUCT, entry(), session)),
                () -> assertThrows(AccessDeniedException.class, () -> stock.recordMovement(PRODUCT, movement(), session)));
        verifyNoInteractions(orderService, stockService, orderScope, tenants);
    }

    private Authentication auth(String... roles) {
        return setAuthorities(Stream.concat(
                Arrays.stream(roles).map(role -> "ROLE_" + role),
                Stream.concat(Arrays.stream(WRITE_PERMISSIONS), Stream.of("supplements.stock.read")))
                .toArray(String[]::new));
    }

    private Authentication setAuthorities(String... names) {
        Authentication session = new UsernamePasswordAuthenticationToken("v7-synthetic", "unused",
                Arrays.stream(names).map(SimpleGrantedAuthority::new).toList());
        SecurityContextHolder.getContext().setAuthentication(session);
        return session;
    }

    private StockEntryRequest entry() { return new StockEntryRequest(BRANCH, PRODUCT, 1, "Entrada sintética"); }
    private StockMovementRequest movement() { return new StockMovementRequest("SALIDA", 1, "Salida sintética"); }

    @Configuration
    @EnableMethodSecurity
    static class Config {
        @Bean SupplementOrderService orderService() { return mock(SupplementOrderService.class); }
        @Bean SupplementStockService stockService() { return mock(SupplementStockService.class); }
        @Bean OrderScopeGuard orderScope() { return mock(OrderScopeGuard.class); }
        @Bean TenantScopeResolver tenants() { return mock(TenantScopeResolver.class); }
        @Bean AdminOrderController orders(SupplementOrderService service, OrderScopeGuard guard) {
            return new AdminOrderController(service, guard);
        }
        @Bean SupplementStockController stock(SupplementStockService service, TenantScopeResolver guard) {
            return new SupplementStockController(service, guard);
        }
    }
}
