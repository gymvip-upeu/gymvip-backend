package com.gymvip.controller;

import com.gymvip.service.EnterpriseResourceCode;

import com.gymvip.entity.Account;
import com.gymvip.service.SupplementStockService;
import com.gymvip.dto.SupplementStockDtos.StockMovementRequest;
import org.springframework.security.access.AccessDeniedException;
import com.gymvip.security.TenantScopeResolver;
import com.gymvip.service.AuditService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Time;
import java.util.*;

/**
 * Controlador unificado para los módulos empresariales V32 aislados por empresa/sede:
 * RRHH & Turnos (EMP-03), Inventario por Sede (EMP-06), Activos (EMP-07),
 * Proveedores & Compras (EMP-08), Cajas & Movimientos (EMP-09) y Fidelización (EMP-13).
 */
@RestController
@RequestMapping("/api/v1/enterprise/ops")
public class EnterpriseOperationsController {

    private final JdbcTemplate jdbc;
    private final TenantScopeResolver scope;
    private final AuditService audit;
    private final SupplementStockService stock;
    private final com.gymvip.service.StaffShiftSchedulingService shiftScheduling;

    public EnterpriseOperationsController(JdbcTemplate jdbc,TenantScopeResolver scope,AuditService audit,SupplementStockService stock) {
        this(jdbc,scope,audit,stock,new com.gymvip.service.StaffShiftSchedulingService(jdbc,scope,audit,java.time.Clock.systemUTC()));
    }
    @org.springframework.beans.factory.annotation.Autowired
    public EnterpriseOperationsController(JdbcTemplate jdbc,TenantScopeResolver scope,AuditService audit,SupplementStockService stock,com.gymvip.service.StaffShiftSchedulingService shiftScheduling) {
        this.jdbc=jdbc;this.scope=scope;this.audit=audit;this.stock=stock;this.shiftScheduling=shiftScheduling;
    }
    // =========================================================================
    // 1. RECURSOS HUMANOS Y TURNOS (EMP-03)
    // =========================================================================

    @GetMapping("/hr/profiles")
    @PreAuthorize("hasAuthority('employees.read')")
    public List<Map<String, Object>> listStaffProfiles(Authentication auth, @RequestParam(required = false) UUID branchId) {
        Account actor = scope.resolveActor(auth);
        UUID effectiveBranch = operationalBranch(actor, branchId);
        return jdbc.queryForList(
                "SELECT sp.id, sp.account_id, a.email, a.first_name, a.last_name, sp.job_title, sp.document_number, " +
                        "sp.hire_date, sp.shift_pattern, sp.specialty, sp.emergency_contact, sp.is_active, sp.branch_id " +
                        "FROM staff_profiles sp JOIN accounts a ON a.id = sp.account_id " +
                        "WHERE sp.branch_id = ? ORDER BY a.email ASC",
                effectiveBranch
        );
    }

    public record StaffProfileUpsert(UUID accountId, UUID branchId, String jobTitle, String documentNumber,
                                     String hireDate, String shiftPattern, String specialty, String emergencyContact) {}

    @PostMapping("/hr/profiles")
    @PreAuthorize("hasAuthority('employees.create')")
    @Transactional
    public ResponseEntity<Map<String, Object>> upsertStaffProfile(@RequestBody StaffProfileUpsert req, Authentication auth) {
        Account actor = scope.resolveActor(auth);
        UUID branchId = operationalBranch(actor, req.branchId());
        UUID orgId = organizationForBranch(actor, branchId);
        if (req.accountId() == null || req.jobTitle() == null || req.jobTitle().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "Cuenta y cargo son obligatorios."));
        }
        verifyAccountInOrg(req.accountId(), actor, branchId);
        int exists = jdbc.queryForObject("SELECT count(*) FROM staff_profiles WHERE account_id = ?", Integer.class, req.accountId());
        Date hDate = (req.hireDate() != null && !req.hireDate().isBlank()) ? Date.valueOf(req.hireDate()) : null;
        if (exists > 0) {
            jdbc.update(
                    "UPDATE staff_profiles SET branch_id = ?, job_title = ?, document_number = ?, hire_date = ?, shift_pattern = ?, specialty = ?, emergency_contact = ?, updated_at = NOW() WHERE account_id = ?",
                    branchId, req.jobTitle().trim(), req.documentNumber(), hDate, req.shiftPattern(), req.specialty(), req.emergencyContact(), req.accountId()
            );
        } else {
            jdbc.update(
                    "INSERT INTO staff_profiles(id, account_id, organization_id, branch_id, job_title, document_number, hire_date, shift_pattern, specialty, emergency_contact) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    UUID.randomUUID(), req.accountId(), orgId, branchId, req.jobTitle().trim(), req.documentNumber(), hDate, req.shiftPattern(), req.specialty(), req.emergencyContact()
            );
        }
        audit.recordEvent(actor.getEmail(), "HR_PROFILE_UPSERT", "StaffProfile", req.accountId().toString(), req.jobTitle());
        return ResponseEntity.ok(Map.of("saved", true, "accountId", req.accountId()));
    }

    @GetMapping("/hr/shifts")
    @PreAuthorize("hasAuthority('employees.read')")
    public List<Map<String, Object>> listShifts(Authentication auth, @RequestParam(required = false) UUID branchId) {
        return shiftScheduling.list(auth,branchId);
    }

    public record ShiftCommand(@jakarta.validation.constraints.NotNull UUID requestId,
            @jakarta.validation.constraints.NotNull @jakarta.validation.constraints.Min(0) @jakarta.validation.constraints.DecimalMax("2147483646") @jakarta.validation.constraints.Digits(integer=10,fraction=0) BigDecimal expectedRevision,
            @jakarta.validation.constraints.NotBlank String action,String shiftDate,String startTime,String endTime,@jakarta.validation.constraints.Size(max=400) String notes,
            @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(min=8,max=300) String reason,@jakarta.validation.constraints.AssertTrue boolean confirmed){}
    @PostMapping("/hr/shifts/{id}/commands") @PreAuthorize("hasAuthority('employees.create')")
    public ResponseEntity<?> changeShift(@PathVariable UUID id,@RequestParam UUID organizationId,@RequestParam UUID branchId,Authentication auth,@jakarta.validation.Valid @RequestBody ShiftCommand c){
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(shiftScheduling.change(auth,organizationId,branchId,id,new com.gymvip.service.StaffShiftSchedulingService.Command(c.requestId(),c.expectedRevision().intValueExact(),c.action(),c.shiftDate(),c.startTime(),c.endTime(),c.notes(),c.reason(),c.confirmed())));
    }
    @GetMapping("/hr/shifts/{id}/schedule-history") @PreAuthorize("hasAuthority('employees.read')")
    public ResponseEntity<?> shiftHistory(@PathVariable UUID id,@RequestParam UUID organizationId,@RequestParam UUID branchId,Authentication auth){return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(shiftScheduling.history(auth,organizationId,branchId,id));}

    public record CreateShiftRequest(UUID accountId, UUID branchId, String shiftDate, String startTime, String endTime, String notes) {}

    @PostMapping("/hr/shifts")
    @PreAuthorize("hasAuthority('employees.create')")
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public ResponseEntity<Map<String, Object>> createShift(@RequestBody CreateShiftRequest req, Authentication auth) {
        return ResponseEntity.status(HttpStatus.CREATED).body(shiftScheduling.create(auth,req.branchId(),req.accountId(),req.shiftDate(),req.startTime(),req.endTime(),req.notes()));
    }

    // =========================================================================
    // 2. INVENTARIO MULTI-SEDE Y KARDEX (EMP-06)
    // =========================================================================

    @GetMapping("/inventory")
    @PreAuthorize("hasAuthority('inventory.read')")
    public List<Map<String, Object>> listBranchInventory(Authentication auth, @RequestParam(required = false) UUID branchId) {
        Account actor = scope.resolveActor(auth);
        UUID effectiveBranch = operationalBranch(actor, branchId);
        return jdbc.queryForList(
                """
                SELECT s.id AS supplement_id,s.name,s.brand,s.category,s.price_pen,
                    s.stock AS stock_available,s.min_stock AS min_stock_threshold,? AS branch_id,
                    COALESCE((SELECT SUM(i.quantity) FROM supplement_order_items i
                        JOIN supplement_orders o ON o.id=i.order_id
                        WHERE i.supplement_id=s.id AND o.stock_reserved AND NOT o.stock_released
                        AND o.order_status NOT IN ('ENTREGADO','CANCELADO','RECHAZADO','EXPIRADO')),0) AS stock_reserved
                FROM supplements s WHERE COALESCE(s.branch_id,CAST(? AS uuid))=? ORDER BY s.name,s.id
                """, effectiveBranch,TenantScopeResolver.DEFAULT_BRANCH_ID,effectiveBranch
        );
    }

    public record InventoryAdjustRequest(UUID branchId, UUID supplementId, String movementType, int quantityDelta, String reason) {}

    @PostMapping("/inventory/adjust")
    @PreAuthorize("hasAuthority('inventory.adjust')")
    @Transactional
    public ResponseEntity<Map<String, Object>> adjustInventory(@RequestBody InventoryAdjustRequest req, Authentication auth) {
        Account actor = scope.resolveActor(auth);
        UUID branchId = operationalBranch(actor, req.branchId());
        if (req.supplementId() == null || req.quantityDelta() == 0 || req.quantityDelta() == Integer.MIN_VALUE || req.reason() == null || req.reason().isBlank() || req.reason().length() > 300) {
            return ResponseEntity.badRequest().body(Map.of("message", "Suplemento, cantidad distinta de cero y motivo son obligatorios."));
        }
        return ResponseEntity.ok(applyStockDelta(branchId, req.supplementId(),
                req.movementType() != null ? req.movementType() : "AJUSTE",
                req.quantityDelta(), req.reason().trim(), actor.getEmail()));
    }

    private Map<String, Object> applyStockDelta(UUID branchId, UUID supplementId, String movementType,
                                              int delta, String reason, String actorEmail) {
        if (!branchId.equals(stock.productBranch(supplementId))) {
            throw new AccessDeniedException("El suplemento no pertenece a la sede seleccionada.");
        }
        var movement = stock.recordMovement(supplementId,
                new StockMovementRequest(delta > 0 ? "ENTRADA" : "SALIDA", Math.abs(delta), reason), actorEmail);
        int next = movement.newStock();
        // Preserve the enterprise movement history; available stock has one canonical source.
        jdbc.update(
                "INSERT INTO inventory_movements(id, branch_id, supplement_id, movement_type, quantity_delta, stock_after, reason, actor_email) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), branchId, supplementId, movementType.toUpperCase(Locale.ROOT), delta, next, reason, actorEmail
        );
        return Map.of("supplementId", supplementId, "branchId", branchId, "stockAfter", next);
    }

    @GetMapping("/inventory/movements")
    @PreAuthorize("hasAuthority('inventory.read')")
    public List<Map<String, Object>> listInventoryMovements(Authentication auth, @RequestParam(required = false) UUID branchId) {
        Account actor = scope.resolveActor(auth);
        UUID effectiveBranch = operationalBranch(actor, branchId);
        return jdbc.queryForList(
                "SELECT m.id, s.name AS supplement_name, m.movement_type, m.quantity_delta, m.stock_after, m.reason, m.actor_email, m.created_at_utc " +
                        "FROM inventory_movements m JOIN supplements s ON s.id = m.supplement_id WHERE m.branch_id = ? ORDER BY m.created_at_utc DESC LIMIT 80",
                effectiveBranch
        );
    }

    // =========================================================================
    // 3. ACTIVOS, MÁQUINAS Y EQUIPOS (EMP-07)
    // =========================================================================

    @GetMapping("/assets")
    @PreAuthorize("hasAuthority('branches.read')")
    public List<Map<String, Object>> listAssets(Authentication auth, @RequestParam(required = false) UUID branchId) {
        Account actor = scope.resolveActor(auth);
        UUID effectiveBranch = operationalBranch(actor, branchId);
        return jdbc.queryForList(
                "SELECT id, asset_code, name, category, brand, serial_number, zone_location, operational_status, last_maintenance_date, next_maintenance_date, notes, branch_id " +
                        "FROM gym_equipment_assets WHERE branch_id = ? ORDER BY name ASC",
                effectiveBranch
        );
    }

    public record CreateAssetRequest(UUID branchId, String assetCode, String name, String category, String brand,
                                     String serialNumber, String zoneLocation, String nextMaintenanceDate, String notes) {}

    @PostMapping("/assets")
    @PreAuthorize("hasAuthority('incidents.manage')")
    @Transactional
    public ResponseEntity<Map<String, Object>> createAsset(@RequestBody CreateAssetRequest req, Authentication auth) {
        Account actor = scope.resolveActor(auth);
        UUID branchId = operationalBranch(actor, req.branchId());
        UUID orgId = organizationForBranch(actor, branchId);
        if (req.name() == null || req.name().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "Indica el nombre del equipo."));
        }
        UUID id = UUID.randomUUID();
        String code = EnterpriseResourceCode.ASSET.resolve(req.assetCode(),id);
        Date nextMaint = (req.nextMaintenanceDate() != null && !req.nextMaintenanceDate().isBlank()) ? Date.valueOf(req.nextMaintenanceDate()) : null;
        jdbc.update(
                "INSERT INTO gym_equipment_assets(id, organization_id, branch_id, asset_code, name, category, brand, serial_number, zone_location, next_maintenance_date, notes) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, orgId, branchId, code, req.name().trim(),
                req.category() != null ? req.category().trim() : "MUSCULACIÓN", req.brand(), req.serialNumber(), req.zoneLocation(), nextMaint, req.notes()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id, "assetCode", code));
    }

    @PatchMapping("/assets/{id}/status")
    @PreAuthorize("hasAuthority('incidents.manage')")
    @Transactional
    public ResponseEntity<Map<String, Object>> updateAssetStatus(@PathVariable UUID id, @RequestBody Map<String, String> body, Authentication auth) {
        Account actor = scope.resolveActor(auth);
        String nextStatus = String.valueOf(body.getOrDefault("operationalStatus", "OPERATIVO")).toUpperCase(Locale.ROOT);
        if (!Set.of("OPERATIVO", "MANTENIMIENTO", "FUERA_DE_SERVICIO", "BAJA").contains(nextStatus)) {
            return ResponseEntity.badRequest().body(Map.of("message", "Estado de activo inválido."));
        }
        List<Map<String, Object>> existing = jdbc.queryForList(
                "SELECT organization_id, branch_id FROM gym_equipment_assets WHERE id = ?", id
        );
        if (existing.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        scope.effectiveOrganizationId(actor, (UUID) existing.getFirst().get("organization_id"));
        scope.effectiveBranchId(actor, (UUID) existing.getFirst().get("branch_id"));
        jdbc.update("UPDATE gym_equipment_assets SET operational_status = ?, updated_at = NOW() WHERE id = ?", nextStatus, id);
        audit.recordEvent(actor.getEmail(), "ASSET_STATUS_CHANGED", "EquipmentAsset", id.toString(), nextStatus);
        return ResponseEntity.ok(Map.of("id", id, "operationalStatus", nextStatus));
    }

    // =========================================================================
    // 4. PROVEEDORES Y ÓRDENES DE COMPRA (EMP-08)
    // =========================================================================

    @GetMapping("/suppliers")
    @PreAuthorize("hasAuthority('inventory.read')")
    public List<Map<String, Object>> listSuppliers(Authentication auth,
            @RequestParam(required = false) UUID organizationId) {
        Account actor = scope.resolveActor(auth);
        UUID orgId = requestedOrganization(actor, organizationId);
        return jdbc.queryForList("SELECT id, ruc, business_name, category, contact_name, phone, email, status FROM suppliers WHERE organization_id = ? ORDER BY business_name ASC", orgId);
    }

    public record CreateSupplierRequest(String ruc, String businessName, String category, String contactName, String phone, String email) {}

    public ResponseEntity<Map<String, Object>> createSupplier(CreateSupplierRequest req, Authentication auth) {
        return createSupplier(req, auth, null);
    }

    @PostMapping("/suppliers")
    @PreAuthorize("hasAuthority('inventory.adjust')")
    @Transactional
    public ResponseEntity<Map<String, Object>> createSupplier(@RequestBody CreateSupplierRequest req, Authentication auth,
            @RequestParam(required = false) UUID organizationId) {
        Account actor = scope.resolveActor(auth);
        UUID orgId = requestedOrganization(actor, organizationId);
        if (req.ruc() == null || !req.ruc().trim().matches("^[0-9]{11}$") || req.businessName() == null || req.businessName().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "RUC de 11 dígitos numéricos y razón social son obligatorios."));
        }
        UUID id = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO suppliers(id, organization_id, ruc, business_name, category, contact_name, phone, email) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                id, orgId, req.ruc().trim(), req.businessName().trim(), req.category() != null ? req.category().trim() : "SUPLEMENTOS", req.contactName(), req.phone(), req.email()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id, "ruc", req.ruc().trim()));
    }

    @GetMapping("/purchase-orders")
    @PreAuthorize("hasAuthority('inventory.read')")
    public List<Map<String, Object>> listPurchaseOrders(Authentication auth, @RequestParam(required = false) UUID branchId) {
        Account actor = scope.resolveActor(auth);
        UUID effectiveBranch = operationalBranch(actor, branchId);
        return jdbc.queryForList(
                "SELECT po.id, po.order_number, s.business_name AS supplier_name, po.status, po.total_pen, po.notes, po.created_by, po.created_at_utc, po.received_at_utc " +
                        "FROM purchase_orders po JOIN suppliers s ON s.id = po.supplier_id WHERE po.branch_id = ? ORDER BY po.created_at_utc DESC LIMIT 80",
                effectiveBranch
        );
    }

    public record PurchaseOrderItemInput(UUID supplementId, String description, int quantity, BigDecimal unitCostPen) {}
    public record CreatePurchaseOrderRequest(UUID branchId, UUID supplierId, String notes, List<PurchaseOrderItemInput> items) {}

    @PostMapping("/purchase-orders")
    @PreAuthorize("hasAuthority('inventory.adjust')")
    @Transactional
    public ResponseEntity<Map<String, Object>> createPurchaseOrder(@RequestBody CreatePurchaseOrderRequest req, Authentication auth) {
        Account actor = scope.resolveActor(auth);
        UUID branchId = operationalBranch(actor, req.branchId());
        UUID orgId = organizationForBranch(actor, branchId);
        if (req.supplierId() == null || req.items() == null || req.items().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("message", "Proveedor e ítems son obligatorios."));
        }
        List<Map<String, Object>> supRows = jdbc.queryForList("SELECT organization_id FROM suppliers WHERE id = ?", req.supplierId());
        if (supRows.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("message", "Proveedor no encontrado."));
        }
        scope.effectiveOrganizationId(actor, (UUID) supRows.getFirst().get("organization_id"));
        if (!orgId.equals(supRows.getFirst().get("organization_id")))
            throw new AccessDeniedException("El proveedor no pertenece a la empresa de la sede seleccionada.");
        BigDecimal total = BigDecimal.ZERO;
        for (PurchaseOrderItemInput item : req.items()) {
            if (item.supplementId() != null && !branchId.equals(stock.productBranch(item.supplementId())))
                throw new AccessDeniedException("El suplemento no pertenece a la sede de la compra.");
            if (item.quantity() <= 0 || item.unitCostPen() == null || item.unitCostPen().signum() <= 0) {
                return ResponseEntity.badRequest().body(Map.of("message", "Cantidad y costo unitario deben ser positivos."));
            }
            total = total.add(item.unitCostPen().multiply(BigDecimal.valueOf(item.quantity())));
        }
        UUID poId = UUID.randomUUID();
        String orderNumber = "OC-" + poId.toString().substring(0, 8).toUpperCase(Locale.ROOT);
        jdbc.update(
                "INSERT INTO purchase_orders(id, order_number, organization_id, branch_id, supplier_id, status, total_pen, notes, created_by) VALUES (?, ?, ?, ?, ?, 'APROBADA', ?, ?, ?)",
                poId, orderNumber, orgId, branchId, req.supplierId(), total, req.notes(), actor.getEmail()
        );
        for (PurchaseOrderItemInput item : req.items()) {
            BigDecimal sub = item.unitCostPen().multiply(BigDecimal.valueOf(item.quantity()));
            jdbc.update(
                    "INSERT INTO purchase_order_items(id, purchase_order_id, supplement_id, item_description, quantity, unit_cost_pen, subtotal_pen) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    UUID.randomUUID(), poId, item.supplementId(), item.description() != null ? item.description() : "Insumo", item.quantity(), item.unitCostPen(), sub
            );
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", poId, "orderNumber", orderNumber, "totalPen", total, "status", "APROBADA"));
    }

    @PostMapping("/purchase-orders/{id}/receive")
    @PreAuthorize("hasAuthority('inventory.adjust')")
    @Transactional
    public ResponseEntity<Map<String, Object>> receivePurchaseOrder(@PathVariable UUID id, Authentication auth) {
        Account actor = scope.resolveActor(auth);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT branch_id, status, order_number FROM purchase_orders WHERE id = ? FOR UPDATE", id);
        if (rows.isEmpty()) return ResponseEntity.notFound().build();
        UUID branchId = scope.effectiveBranchId(actor, (UUID) rows.getFirst().get("branch_id"));
        String status = String.valueOf(rows.getFirst().get("status"));
        if ("RECIBIDA".equals(status)) return ResponseEntity.ok(Map.of("id",id,"status","RECIBIDA"));
        if (!"APROBADA".equals(status)) {
            return ResponseEntity.badRequest().body(Map.of("message", "La orden ya fue procesada (" + status + ")."));
        }
        String orderNum = String.valueOf(rows.getFirst().get("order_number"));
        List<Map<String, Object>> items = jdbc.queryForList("SELECT supplement_id, quantity FROM purchase_order_items WHERE purchase_order_id = ? ORDER BY supplement_id,id", id);
        for (Map<String, Object> it : items) {
            UUID suppId = (UUID) it.get("supplement_id");
            int qty = ((Number) it.get("quantity")).intValue();
            if (suppId != null && qty > 0) {
                applyStockDelta(branchId, suppId, "COMPRA", qty, "Recepción " + orderNum, actor.getEmail());
            }
        }
        jdbc.update("UPDATE purchase_orders SET status = 'RECIBIDA', received_by = ?, received_at_utc = NOW() WHERE id = ?", actor.getEmail(), id);
        return ResponseEntity.ok(Map.of("id", id, "status", "RECIBIDA"));
    }

    // =========================================================================
    // 5. CAJAS Y MOVIMIENTOS FINANCIEROS (EMP-09)
    // =========================================================================

    @GetMapping("/cash-registers")
    @PreAuthorize("hasAuthority('payments.read')")
    public List<Map<String, Object>> listCashRegisters(Authentication auth, @RequestParam(required = false) UUID branchId) {
        Account actor = scope.resolveActor(auth);
        UUID effectiveBranch = operationalBranch(actor, branchId);
        return jdbc.queryForList(
                "SELECT id, opened_by, closed_by, opening_amount_pen, expected_closing_pen, declared_closing_pen, status, notes, opened_at_utc, closed_at_utc " +
                        "FROM cash_registers WHERE branch_id = ? ORDER BY opened_at_utc DESC LIMIT 40",
                effectiveBranch
        );
    }

    public record OpenCashRequest(UUID branchId, BigDecimal openingAmountPen, String notes) {}

    @PostMapping("/cash-registers/open")
    @PreAuthorize("hasAuthority('payments.create')")
    @Transactional
    public ResponseEntity<Map<String, Object>> openCashRegister(@RequestBody OpenCashRequest req, Authentication auth) {
        throw new com.gymvip.exception.ConflictException("El formulario de caja cambió. Actualiza el portal para usar la operación identificada y el arqueo explícito.");
    }

    public record CashMovementRequest(String movementType, String paymentMethod, BigDecimal amountPen, String concept) {}

    @PostMapping("/cash-registers/{id}/movements")
    @PreAuthorize("hasAuthority('payments.create')")
    @Transactional
    public ResponseEntity<Map<String, Object>> recordCashMovement(@PathVariable UUID id, @RequestBody CashMovementRequest req, Authentication auth) {
        throw new com.gymvip.exception.ConflictException("El formulario de caja cambió. Actualiza el portal para usar la operación identificada y el arqueo explícito.");
    }

    @PostMapping("/cash-registers/{id}/close")
    @PreAuthorize("hasAuthority('payments.create')")
    @Transactional
    public ResponseEntity<Map<String, Object>> closeCashRegister(@PathVariable UUID id, @RequestBody Map<String, Object> body, Authentication auth) {
        throw new com.gymvip.exception.ConflictException("El formulario de caja cambió. Actualiza el portal para usar la operación identificada y el arqueo explícito.");
    }

    // =========================================================================
    // 6. PROGRAMA DE FIDELIZACIÓN / PUNTOS OPT-IN (EMP-13)
    // =========================================================================

    @GetMapping("/loyalty/clients/{clientId}")
    @PreAuthorize("hasAuthority('members.read')")
    public Map<String, Object> getLoyaltyBalance(@PathVariable UUID clientId, Authentication auth) {
        throw new com.gymvip.exception.ConflictException("Actualiza la consulta de fidelización para utilizar empresa, sede y capacidades explícitas.");
    }

    @PostMapping("/loyalty/clients/{clientId}/opt-in")
    @PreAuthorize("hasAuthority('members.update')")
    public ResponseEntity<Map<String, Object>> toggleLoyalty(@PathVariable UUID clientId, @RequestBody Map<String, Boolean> body, Authentication auth) {
        throw new com.gymvip.exception.ConflictException("Actualiza el formulario de fidelización: se requieren identidad de operación, revisión y consentimiento.");
    }

    @PostMapping("/loyalty/clients/{clientId}/points")
    @PreAuthorize("hasAuthority('members.update')")
    public ResponseEntity<Map<String, Object>> recordLoyaltyPoints(@PathVariable UUID clientId, @RequestBody Map<String, Object> body, Authentication auth) {
        throw new com.gymvip.exception.ConflictException("Actualiza el formulario de puntos para registrar un ajuste entero, revisado e identificado.");
    }

    private UUID requestedOrganization(Account actor, UUID requested) {
        if (scope.isGlobalPlatformRole(actor) && requested == null)
            throw new IllegalArgumentException("Selecciona una empresa para consultar o registrar proveedores.");
        UUID company = scope.effectiveOrganizationId(actor, requested);
        if (scope.isGlobalPlatformRole(actor) && !Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM organizations WHERE id=?)", Boolean.class, company)))
            throw new AccessDeniedException("La empresa seleccionada no existe.");
        return company;
    }

    private UUID operationalBranch(Account actor, UUID requestedBranch) {
        if (scope.isGlobalPlatformRole(actor) && requestedBranch == null)
            throw new IllegalArgumentException("Selecciona una sede para registrar esta operación.");
        return scope.effectiveBranchId(actor, requestedBranch);
    }

    private UUID organizationForBranch(Account actor, UUID branchId) {
        if (!scope.isGlobalPlatformRole(actor)) return scope.effectiveOrganizationId(actor, null);
        UUID company = jdbc.queryForObject("SELECT organization_id FROM branches WHERE id = ?", UUID.class, branchId);
        if (company == null) throw new AccessDeniedException("La sede no tiene una empresa válida.");
        return company;
    }

    private void verifyAccountInOrg(UUID targetAccountId, Account actor, UUID branchId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT a.organization_id,a.primary_branch_id FROM accounts a WHERE a.id=?
            AND EXISTS(SELECT 1 FROM account_roles r WHERE r.account_id=a.id AND r.role_id<>'CLIENTE')
            """, targetAccountId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Cuenta destino no encontrada.");
        }
        UUID targetCompany = (UUID) rows.getFirst().get("organization_id");
        scope.effectiveOrganizationId(actor, targetCompany);
        if (!organizationForBranch(actor, branchId).equals(targetCompany))
            throw new AccessDeniedException("El colaborador no pertenece a la empresa de la sede.");
        UUID primaryBranch = (UUID) rows.getFirst().get("primary_branch_id");
        if (!scope.isCompanyWideRole(actor) && !branchId.equals(primaryBranch))
            throw new AccessDeniedException("El colaborador no está asignado a tu sede.");
    }


}
