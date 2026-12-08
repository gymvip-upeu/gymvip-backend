package com.gymvip.service;

import com.gymvip.security.OrderScopeGuard;

import com.gymvip.service.MemberWorkspaceService;
import com.gymvip.dto.SupplementOrderDtos.*;
import com.gymvip.repository.MemberSupplementStock;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.InsufficientSupplementStockException;
import com.gymvip.exception.ResourceNotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
@Transactional
public class SupplementOrderService {

    private final JdbcTemplate jdbc;
    private final MemberWorkspaceService workspaceService;
    private final Clock clock;
    private final boolean sandboxBookkeeping;
    private final SecureRandom secureRandom = new SecureRandom();

    public SupplementOrderService(JdbcTemplate jdbc, MemberWorkspaceService workspaceService, Clock clock) {
        this(jdbc,workspaceService,clock,false);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public SupplementOrderService(JdbcTemplate jdbc, MemberWorkspaceService workspaceService, Clock clock,
            @org.springframework.beans.factory.annotation.Value("${GYMVIP_POS_SANDBOX_ENABLED:false}") boolean sandboxBookkeeping) {
        this.jdbc = jdbc;
        this.workspaceService = workspaceService;
        this.clock = clock;
        this.sandboxBookkeeping = sandboxBookkeeping;
    }

    private Instant now() {
        return clock.instant();
    }

    /** Bind UTC instants explicitly for the schema's timestamp-without-time-zone columns. */
    private int updateSql(String sql, Object... values) {
        Object[] parameters = Arrays.stream(values)
                .map(value -> value instanceof Instant instant ? LocalDateTime.ofInstant(instant, ZoneOffset.UTC) : value)
                .toArray();
        return jdbc.update(sql, parameters);
    }

    private String generateSecureToken(String prefix, int byteLength) {
        byte[] bytes = new byte[byteLength];
        secureRandom.nextBytes(bytes);
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private UUID getAccountIdByEmail(String email) {
        var list = jdbc.query("SELECT id FROM accounts WHERE email = ?", (rs, n) -> rs.getObject("id", UUID.class), email);
        if (list.isEmpty()) throw new AccessDeniedException("Cuenta no encontrada para " + email);
        return list.get(0);
    }

    // =========================================================================
    // 1. GESTIÓN DEL CARRITO PERSISTIDO POR USUARIO
    // =========================================================================

    private UUID getOrCreateCartId(UUID accountId) {
        var existing = jdbc.query("SELECT id FROM member_carts WHERE account_id = ?", (rs, n) -> rs.getObject("id", UUID.class), accountId);
        if (!existing.isEmpty()) {
            return existing.get(0);
        }
        UUID cartId = UUID.randomUUID();
        updateSql("INSERT INTO member_carts (id, account_id, created_at_utc, updated_at_utc) VALUES (?, ?, ?, ?) ON CONFLICT (account_id) DO NOTHING",
                cartId, accountId, now(), now());
        return jdbc.queryForObject("SELECT id FROM member_carts WHERE account_id = ?", UUID.class, accountId);
    }

    private UUID lockCart(UUID accountId) {
        return jdbc.queryForObject("SELECT id FROM member_carts WHERE id = ? FOR UPDATE",
                UUID.class, getOrCreateCartId(accountId));
    }

    public CartSummaryDto getCart(String userEmail) {
        UUID accountId = getAccountIdByEmail(userEmail);
        UUID cartId = getOrCreateCartId(accountId);
        var scope = MemberSupplementStock.forAccount(jdbc, userEmail);

        List<CartItemDto> items = jdbc.query("""
            SELECT i.id, i.supplement_id, s.name, s.brand, s.presentation, s.flavor,
                   s.price_pen, CASE WHEN s.published AND s.availability = 'DISPONIBLE'
                       AND (s.branch_id = ? OR (s.branch_id IS NULL AND ?)) THEN s.stock ELSE 0 END AS stock, i.quantity
            FROM member_cart_items i
            JOIN supplements s ON s.id = i.supplement_id
            WHERE i.cart_id = ?
            ORDER BY i.created_at_utc ASC
        """, (rs, n) -> mapCartItem(rs), scope.branchId(), scope.branchId() != null && scope.legacyInventory(), cartId);

        BigDecimal total = items.stream()
                .map(CartItemDto::subtotalPen)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
        int totalQty = items.stream().mapToInt(CartItemDto::quantity).sum();

        return new CartSummaryDto(cartId, items, total, totalQty);
    }

    private CartItemDto mapCartItem(ResultSet rs) throws SQLException {
        UUID itemId = rs.getObject("id", UUID.class);
        UUID supId = rs.getObject("supplement_id", UUID.class);
        String name = rs.getString("name");
        String brand = rs.getString("brand");
        String pres = rs.getString("presentation");
        String flavor = rs.getString("flavor");
        BigDecimal price = rs.getBigDecimal("price_pen").setScale(2, RoundingMode.HALF_UP);
        int stock = rs.getInt("stock");
        int qty = rs.getInt("quantity");
        BigDecimal subtotal = price.multiply(BigDecimal.valueOf(qty)).setScale(2, RoundingMode.HALF_UP);

        return new CartItemDto(itemId, supId, name, brand, pres, flavor, price, qty, subtotal, stock, null);
    }

    public CartSummaryDto updateCartItem(String userEmail, UpdateCartItemRequest req) {
        UUID accountId = getAccountIdByEmail(userEmail);
        UUID cartId = lockCart(accountId);

        if (req.quantity() <= 0) {
            updateSql("DELETE FROM member_cart_items WHERE cart_id = ? AND supplement_id = ?", cartId, req.supplementId());
        } else {
            int cappedQty = Math.min(req.quantity(), 20);
            Integer previous = jdbc.queryForObject("""
                    SELECT COALESCE((SELECT quantity FROM member_cart_items WHERE cart_id = ? AND supplement_id = ?), 0)
                    """, Integer.class, cartId, req.supplementId());
            if (previous == null || cappedQty > previous) {
                var scope = MemberSupplementStock.forAccount(jdbc, userEmail);
                var product = jdbc.queryForList("SELECT name, stock, branch_id, published, availability FROM supplements WHERE id = ?", req.supplementId())
                        .stream().findFirst().orElseThrow(() -> new ResourceNotFoundException("Suplemento no encontrado."));
                int available = scope.includes((UUID) product.get("branch_id"))
                        && Boolean.TRUE.equals(product.get("published")) && "DISPONIBLE".equals(product.get("availability"))
                        ? (int) product.get("stock") : 0;
                if (cappedQty > available) {
                    throw new InsufficientSupplementStockException(req.supplementId(), (String) product.get("name"), available, cappedQty);
                }
            }
            updateSql("""
                INSERT INTO member_cart_items (id, cart_id, supplement_id, quantity, created_at_utc, updated_at_utc)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (cart_id, supplement_id)
                DO UPDATE SET quantity = EXCLUDED.quantity, updated_at_utc = EXCLUDED.updated_at_utc
            """, UUID.randomUUID(), cartId, req.supplementId(), cappedQty, now(), now());
        }
        updateSql("UPDATE member_carts SET updated_at_utc = ? WHERE id = ?", now(), cartId);
        return getCart(userEmail);
    }

    public void clearCart(String userEmail) {
        UUID accountId = getAccountIdByEmail(userEmail);
        UUID cartId = getOrCreateCartId(accountId);
        updateSql("DELETE FROM member_cart_items WHERE cart_id = ?", cartId);
        updateSql("UPDATE member_carts SET updated_at_utc = ? WHERE id = ?", now(), cartId);
    }

    // =========================================================================
    // 2. CHECKOUT Y CREACIÓN DE PEDIDO CON RESERVA DE STOCK
    // =========================================================================

    public OrderDetailDto checkout(String userEmail, CheckoutRequest req) {
        UUID accountId = getAccountIdByEmail(userEmail);
        UUID clientId = workspaceService.findOwnClient(userEmail)
                .orElseThrow(() -> new AccessDeniedException("Solo los socios activos pueden realizar pedidos de suplementos."));
        var scope = MemberSupplementStock.forAccount(jdbc, userEmail);
        UUID cartId = lockCart(accountId);

        // Manejo de idempotencia
        if (req != null && req.idempotencyKey() != null && !req.idempotencyKey().isBlank()) {
            var existing = jdbc.query("SELECT id FROM supplement_orders WHERE idempotency_key = ? AND account_id = ?",
                    (rs, n) -> rs.getObject("id", UUID.class), req.idempotencyKey().trim(), accountId);
            if (!existing.isEmpty()) {
                return getOrderByIdInternal(existing.get(0));
            }
        }

        var cartRows = jdbc.query("""
            SELECT i.supplement_id, i.quantity
            FROM member_cart_items i
            WHERE i.cart_id = ?
            ORDER BY i.supplement_id
        """, (rs, n) -> new AbstractMap.SimpleEntry<>(rs.getObject("supplement_id", UUID.class), rs.getInt("quantity")), cartId);

        OrderDetailDto result = createOrder(accountId, clientId, scope, cartRows, req, userEmail);
        updateSql("DELETE FROM member_cart_items WHERE cart_id = ?", cartId);
        return result;
    }

    /** Shared transactional reservation and server-price calculation; POS never uses the member cart. */
    OrderDetailDto createOrder(UUID accountId, UUID clientId, MemberSupplementStock scope,
            List<? extends Map.Entry<UUID, Integer>> cartRows, CheckoutRequest req, String actorEmail) {
        if (cartRows.isEmpty()) {
            throw new ConflictException("El carrito de compras está vacío. Agregue productos antes de confirmar el pedido.");
        }

        // Generar identificador legible de pedido (ORD-AAAAMMDD-XXXX)
        String datePrefix = LocalDate.now(clock).format(DateTimeFormatter.BASIC_ISO_DATE);
        String orderNumber = "ORD-" + datePrefix + "-" + (1000 + secureRandom.nextInt(9000));
        UUID orderId = UUID.randomUUID();

        BigDecimal subtotal = BigDecimal.ZERO;
        BigDecimal discountTotal = BigDecimal.ZERO;
        Instant reservationExpiry = now().plus(30, ChronoUnit.MINUTES);
        List<Object[]> orderItems = new ArrayList<>();

        // Bloqueo pesimista y reserva atómica de stock
        for (var row : cartRows) {
            UUID supId = row.getKey();
            int reqQty = row.getValue();

            var locked = jdbc.query("""
                SELECT id, name, brand, presentation, flavor, price_pen, stock, availability, published, version,
                       (branch_id = ? OR (branch_id IS NULL AND ?)) IS TRUE AS in_scope
                FROM supplements
                WHERE id = ?
                FOR UPDATE
            """, (rs, n) -> Map.of(
                    "name", rs.getString("name"),
                    "brand", rs.getString("brand"),
                    "presentation", rs.getString("presentation"),
                    "flavor", rs.getString("flavor") != null ? rs.getString("flavor") : "",
                    "price_pen", rs.getBigDecimal("price_pen"),
                    "stock", rs.getInt("stock"),
                    "availability", rs.getString("availability"),
                    "published", rs.getBoolean("published"),
                    "in_scope", rs.getBoolean("in_scope")
            ), scope.branchId(), scope.branchId() != null && scope.legacyInventory(), supId);

            if (locked.isEmpty()) {
                throw new ResourceNotFoundException("Producto no encontrado durante el checkout.");
            }

            var product = locked.get(0);
            int currentStock = (int) product.get("stock");
            boolean published = (boolean) product.get("published");
            String availability = (String) product.get("availability");

            boolean sellable = (boolean) product.get("in_scope") && published && "DISPONIBLE".equalsIgnoreCase(availability);
            if (!sellable || currentStock < reqQty) {
                throw new InsufficientSupplementStockException(supId, (String) product.get("name"), sellable ? currentStock : 0, reqQty);
            }

            // Consultar si hay promoción vigente
            BigDecimal regularPrice = ((BigDecimal) product.get("price_pen")).setScale(2, RoundingMode.HALF_UP);
            BigDecimal finalPrice = regularPrice;
            UUID promoId = null;
            String promoName = null;

            var promoRows = jdbc.query("""
                SELECT id, name, offer_price_pen
                FROM supplement_promotions
                WHERE supplement_id = ? AND enabled = true
                  AND CURRENT_DATE BETWEEN start_date AND end_date
                ORDER BY priority DESC, offer_price_pen ASC, id ASC LIMIT 1
            """, (rs, n) -> Map.of(
                    "id", rs.getObject("id", UUID.class),
                    "name", rs.getString("name"),
                    "offer_price_pen", rs.getBigDecimal("offer_price_pen")
            ), supId);

            if (!promoRows.isEmpty()) {
                promoId = (UUID) promoRows.get(0).get("id");
                promoName = (String) promoRows.get(0).get("name");
                finalPrice = ((BigDecimal) promoRows.get(0).get("offer_price_pen")).setScale(2, RoundingMode.HALF_UP);
            }

            BigDecimal lineRegularTotal = regularPrice.multiply(BigDecimal.valueOf(reqQty)).setScale(2, RoundingMode.HALF_UP);
            BigDecimal lineFinalTotal = finalPrice.multiply(BigDecimal.valueOf(reqQty)).setScale(2, RoundingMode.HALF_UP);
            BigDecimal lineDiscount = lineRegularTotal.subtract(lineFinalTotal).setScale(2, RoundingMode.HALF_UP);

            subtotal = subtotal.add(lineRegularTotal);
            discountTotal = discountTotal.add(lineDiscount);

            // Descontar stock reservándolo
            int newStock = currentStock - reqQty;
            String newAvailability = newStock > 0 ? "DISPONIBLE" : "AGOTADO";
            updateSql("UPDATE supplements SET stock = ?, availability = ?, updated_at_utc = ? WHERE id = ?",
                    newStock, newAvailability, now(), supId);

            // Registrar movimiento de kardex
            updateSql("""
                INSERT INTO supplement_stock_movements (id, supplement_id, movement_type, quantity, previous_stock, new_stock, reason, actor, created_at_utc)
                VALUES (?, ?, 'SALIDA', ?, ?, ?, ?, ?, ?)
            """, UUID.randomUUID(), supId, reqQty, currentStock, newStock, "RESERVA_CHECKOUT_" + orderNumber, actorEmail, now());

            orderItems.add(new Object[]{UUID.randomUUID(), orderId, supId, product.get("name"), product.get("brand"),
                    product.get("presentation"), product.get("flavor"), regularPrice, finalPrice, promoId, promoName,
                    reqQty, lineFinalTotal});
        }

        BigDecimal total = subtotal.subtract(discountTotal).setScale(2, RoundingMode.HALF_UP);
        String paymentMethod = (req != null && req.paymentMethod() != null && !req.paymentMethod().isBlank())
                ? req.paymentMethod().trim().toUpperCase() : "TRANSFERENCIA_MANUAL";
        String customerNotes = (req != null) ? req.customerNotes() : null;
        String idempotencyKey = (req != null && req.idempotencyKey() != null && !req.idempotencyKey().isBlank())
                ? req.idempotencyKey().trim() : null;

        // Insertar pedido en estado PENDIENTE_PAGO
        updateSql("""
            INSERT INTO supplement_orders (id, order_number, client_id, account_id, branch_id, order_status, payment_status, fulfillment_status,
                                          subtotal_pen, discount_pen, total_pen, payment_method, reservation_expires_at_utc,
                                          stock_reserved, stock_released, customer_notes, idempotency_key, created_at_utc, updated_at_utc)
            VALUES (?, ?, ?, ?, ?, 'PENDIENTE_PAGO', 'PENDIENTE', 'PENDIENTE', ?, ?, ?, ?, ?, true, false, ?, ?, ?, ?)
        """, orderId, orderNumber, clientId, accountId, scope.branchId(), subtotal, discountTotal, total, paymentMethod,
                reservationExpiry, customerNotes, idempotencyKey, now(), now());
        if(sandboxBookkeeping && Set.of("EFECTIVO_MOSTRADOR","YAPE","PLIN","TRANSFERENCIA_MANUAL").contains(paymentMethod))
            jdbc.update("UPDATE supplement_orders SET payment_environment='SANDBOX' WHERE id=?",orderId);

        for (Object[] item : orderItems) {
            updateSql("""
                INSERT INTO supplement_order_items (id, order_id, supplement_id, product_name, product_brand, product_presentation, product_flavor,
                                                   unit_regular_price_pen, unit_final_price_pen, applied_promotion_id, applied_promotion_name,
                                                   quantity, line_total_pen)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, item);
        }

        // Auditoría
        recordOrderAudit(orderId, "ORDER_CREATED", null, "PENDIENTE_PAGO", actorEmail,
                "Pedido creado con reserva de stock por 30 minutos. Total: S/ " + total);

        return getOrderByIdInternal(orderId);
    }

    // =========================================================================
    // 3. REGISTRO DE EVIDENCIA Y PAGO POR EL CLIENTE
    // =========================================================================

    public OrderDetailDto submitPaymentEvidence(String userEmail, UUID orderId, PaymentEvidenceSubmitRequest req) {
        UUID accountId = getAccountIdByEmail(userEmail);

        var order = jdbc.query("""
            SELECT id, order_number, order_status, payment_status, payment_method, total_pen, payment_reference, stock_released, reservation_expires_at_utc
            FROM supplement_orders
            WHERE id = ? AND account_id = ?
            FOR UPDATE
        """, (rs, n) -> Map.of(
                "order_number", rs.getString("order_number"),
                "order_status", rs.getString("order_status"),
                "payment_status", rs.getString("payment_status"),
                "payment_method", rs.getString("payment_method"),
                "total_pen", rs.getBigDecimal("total_pen"),
                "stock_released", rs.getBoolean("stock_released"),
                "reservation_expires", rs.getTimestamp("reservation_expires_at_utc") != null ? rs.getTimestamp("reservation_expires_at_utc").toLocalDateTime().toInstant(ZoneOffset.UTC) : now()
        ), orderId, accountId);

        if (order.isEmpty()) {
            throw new ResourceNotFoundException("Pedido no encontrado.");
        }

        var orderData = order.get(0);
        if ("TARJETA_PASARELA".equals(orderData.get("payment_method")))
            throw new ConflictException("El pedido Culqi se confirma por el proveedor; no admite evidencia manual.");
        String currentOrderStatus = (String) orderData.get("order_status");
        boolean stockReleased = (boolean) orderData.get("stock_released");
        Instant expires = (Instant) orderData.get("reservation_expires");

        if (stockReleased || now().isAfter(expires)) {
            throw new ConflictException("La reserva de stock de este pedido expiró. Por favor genere un nuevo pedido desde el catálogo.");
        }

        if (!List.of("CREADO", "PENDIENTE_PAGO", "PAGADO_POR_VERIFICAR").contains(currentOrderStatus)) {
            throw new ConflictException("El pedido no se encuentra en estado pendiente de pago (Estado actual: " + currentOrderStatus + ")");
        }

        String ref = req.paymentReference().trim();
        if(ref.isBlank() || ref.length()>100 || ref.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("La referencia debe tener entre 1 y 100 caracteres válidos.");

        // Control estricto anti-reutilización de referencia de pago
        var duplicateRef = jdbc.query("""
            SELECT o.order_number FROM supplement_orders o JOIN branches b ON b.id=o.branch_id
            JOIN supplement_orders target ON target.id=? JOIN branches tb ON tb.id=target.branch_id
            WHERE upper(trim(o.payment_reference))=upper(?) AND o.id<>? AND b.organization_id=tb.organization_id
                AND o.payment_method=target.payment_method AND o.payment_status IN ('EVIDENCIA_SUBIDA','VERIFICADO')
        """, (rs, n) -> rs.getString("order_number"), orderId,ref,orderId);

        if (!duplicateRef.isEmpty()) {
            throw new ConflictException("La referencia ya está en revisión o confirmada en esta empresa. No se registró otra evidencia.");
        }

        updateSql("""
            UPDATE supplement_orders
            SET payment_reference = ?, payment_evidence_url = ?, payment_evidence_notes = ?,
                payment_evidence_at_utc = ?, order_status = 'PAGADO_POR_VERIFICAR',
                payment_status = 'EVIDENCIA_SUBIDA', updated_at_utc = ?
            WHERE id = ?
        """, ref, req.paymentEvidenceUrl(), req.paymentNotes(), now(), now(), orderId);

        recordOrderAudit(orderId, "PAYMENT_EVIDENCE_SUBMITTED", currentOrderStatus, "PAGADO_POR_VERIFICAR", userEmail,
                "Evidencia de pago subida con referencia: " + ref);

        return getOrderByIdInternal(orderId);
    }

    // =========================================================================
    // 4. VERIFICACIÓN Y APROBACIÓN DE PAGO POR RECEPCIÓN / ADMIN
    // =========================================================================

    public OrderDetailDto approvePayment(UUID orderId, PaymentApprovalRequest req, String adminActor) {
        return approvePayment(orderId, req, adminActor, false);
    }

    public OrderDetailDto approvePayment(UUID orderId, PaymentApprovalRequest req, String actor, boolean cashOnly) {
        if(req==null || req.verifiedAmountPen()==null || req.verifiedAmountPen().signum()<=0 || req.verifiedAmountPen().scale()>2
                || req.verifiedAmountPen().compareTo(new BigDecimal("9999999999.99"))>0 || req.notes()!=null && req.notes().length()>500)
            throw new IllegalArgumentException("Indica un importe positivo válido con hasta dos decimales y notas de hasta 500 caracteres.");
        var order = jdbc.query("""
            SELECT id, order_number, order_status, payment_status, payment_method, total_pen, stock_released, client_id,
                   reservation_expires_at_utc,financial_review_required
            FROM supplement_orders
            WHERE id = ?
            FOR UPDATE
        """, (rs, n) -> Map.of(
                "order_number", rs.getString("order_number"),
                "order_status", rs.getString("order_status"),
                "payment_status", rs.getString("payment_status"),
                "payment_method", rs.getString("payment_method"),
                "reservation_expires_at_utc", rs.getTimestamp("reservation_expires_at_utc") == null
                        ? Instant.MAX : rs.getTimestamp("reservation_expires_at_utc").toLocalDateTime().toInstant(ZoneOffset.UTC),
                "total_pen", rs.getBigDecimal("total_pen"),
                "stock_released", rs.getBoolean("stock_released"),
                "client_id", rs.getObject("client_id", UUID.class),
                "financial_review_required",rs.getBoolean("financial_review_required")
        ), orderId);

        if (order.isEmpty()) throw new ResourceNotFoundException("Pedido no encontrado.");

        var data = order.get(0);
        String currentOrderStatus = (String) data.get("order_status");
        String currentPaymentStatus = (String) data.get("payment_status");
        BigDecimal expectedTotal = (BigDecimal) data.get("total_pen");
        boolean stockReleased = (boolean) data.get("stock_released");
        UUID clientId = (UUID) data.get("client_id");
        if(Boolean.TRUE.equals(data.get("financial_review_required")))throw new ConflictException("El pedido tiene una revisión financiera pendiente; no se confirmó otro pago.");

        if (cashOnly && !"EFECTIVO_MOSTRADOR".equals(data.get("payment_method"))) {
            throw new AccessDeniedException("Recepción solo puede confirmar pagos en efectivo.");
        }
        if ("TARJETA_PASARELA".equals(data.get("payment_method"))) {
            throw new AccessDeniedException("El pago digital solo se confirma mediante verificación del proveedor.");
        }

        if ("VERIFICADO".equalsIgnoreCase(currentPaymentStatus)) {
            new OrderPaymentLedger(jdbc).manualReplay(orderId,req.verifiedAmountPen(),req.existingCashMovementId());
            return getOrderByIdInternal(orderId);
        }

        if (stockReleased) {
            throw new ConflictException("No se puede aprobar un pedido cuyo stock ya fue liberado por cancelación o expiración.");
        }
        if (now().isAfter((Instant) data.get("reservation_expires_at_utc"))) {
            throw new ConflictException("La reserva de stock venció; el pago debe revisarse sin confirmar este pedido.");
        }

        BigDecimal verifiedAmount = req.verifiedAmountPen().setScale(2, RoundingMode.HALF_UP);
        if (verifiedAmount.compareTo(expectedTotal) != 0) {
            throw new ConflictException("Confirma el importe exacto aplicado al pedido. El vuelto no se registra como otro ingreso.");
        }

        // A synthetic counter sale and its cash posting commit or roll back together.
        new OrderPaymentLedger(jdbc).recordManual(orderId,req.verifiedAmountPen(),actor,req.existingCashMovementId());

        updateSql("""
            UPDATE supplement_orders
            SET order_status = 'CONFIRMADO_PREPARACION', payment_status = 'VERIFICADO',
                fulfillment_status = 'EN_PREPARACION', verified_by = ?, verified_at_utc = ?,
                verified_amount_pen = ?, updated_at_utc = ?
            WHERE id = ?
        """, actor, now(), verifiedAmount, now(), orderId);

        recordOrderAudit(orderId, "PAYMENT_APPROVED", currentOrderStatus, "CONFIRMADO_PREPARACION", actor,
                "Pago verificado por S/ " + verifiedAmount + ". Notas: " + (req.notes() != null ? req.notes() : ""));

        // Notificación Outbox al socio
        queueOutboxPush(clientId, "Pago Aprobado: Pedido " + data.get("order_number"),
                "Hemos verificado tu pago de S/ " + verifiedAmount + ". Tu pedido está en preparación.");

        return getOrderByIdInternal(orderId);
    }

    /** Invocado únicamente después de verificar evento y cargo directamente con Culqi. */
    public OrderDetailDto confirmCulqiPayment(UUID orderId, BigDecimal amountPen, String chargeId) {
        return confirmProviderPayment(orderId,amountPen,chargeId,"CULQI");
    }

    /** Internal callback: provider identity and amount must already be verified by the server adapter. */
    public OrderDetailDto confirmProviderPayment(UUID orderId,BigDecimal amountPen,String chargeId,String provider) {
        if(!Set.of("CULQI","MERCADOPAGO_SANDBOX").contains(provider)
                || ("MERCADOPAGO_SANDBOX".equals(provider) && (chargeId==null || !chargeId.matches("mp_test_ORDTST[A-Z0-9]{10,60}"))))
            throw new IllegalArgumentException("Proveedor de pago no autorizado.");
        var rows = jdbc.query("""
            SELECT order_number,order_status,payment_status,payment_method,total_pen,stock_released,
                   reservation_expires_at_utc,client_id,financial_review_required
            FROM supplement_orders WHERE id=? FOR UPDATE
        """, (rs, ignored) -> Map.of(
                "order_number", rs.getString("order_number"),
                "order_status", rs.getString("order_status"),
                "payment_status", rs.getString("payment_status"),
                "payment_method", rs.getString("payment_method"),
                "total_pen", rs.getBigDecimal("total_pen"),
                "stock_released", rs.getBoolean("stock_released"),
                "reservation_expires_at_utc", rs.getTimestamp("reservation_expires_at_utc").toLocalDateTime().toInstant(ZoneOffset.UTC),
                "client_id", rs.getObject("client_id", UUID.class),
                "financial_review_required",rs.getBoolean("financial_review_required")
        ), orderId);
        if (rows.isEmpty()) throw new ConflictException("El pedido pagado ya no existe.");
        var data = rows.getFirst();
        if("VERIFICADO".equals(data.get("payment_status")) && !Boolean.TRUE.equals(data.get("financial_review_required"))
                && new OrderPaymentLedger(jdbc).providerReplay(orderId,amountPen,provider,chargeId)) return getOrderByIdInternal(orderId);
        if (Boolean.TRUE.equals(data.get("financial_review_required")) || !"TARJETA_PASARELA".equals(data.get("payment_method")) ||
                !"PENDIENTE".equals(data.get("payment_status")) ||
                (boolean) data.get("stock_released") ||
                !"PENDIENTE_PAGO".equals(data.get("order_status")) ||
                !((Instant) data.get("reservation_expires_at_utc")).isAfter(now()) ||
                ((BigDecimal) data.get("total_pen")).compareTo(amountPen) != 0)
            throw new ConflictException("El pedido requiere revisión: reserva, importe o estado ya no coinciden.");
        new OrderPaymentLedger(jdbc).recordProvider(orderId,amountPen,provider,chargeId);
        updateSql("""
            UPDATE supplement_orders
            SET order_status='CONFIRMADO_PREPARACION',payment_status='VERIFICADO',
                fulfillment_status='EN_PREPARACION',payment_reference=?,verified_by=?,
                verified_at_utc=?,verified_amount_pen=?,updated_at_utc=?
            WHERE id=?
        """, chargeId,provider, now(), amountPen, now(), orderId);
        recordOrderAudit(orderId, provider+"_PAYMENT_VERIFIED", "PENDIENTE_PAGO", "CONFIRMADO_PREPARACION", provider,
                "Cargo verificado por el proveedor: " + chargeId);
        queueOutboxPush((UUID) data.get("client_id"), "Pago confirmado: Pedido " + data.get("order_number"),
                "Tu pago digital fue confirmado. Estamos preparando tu pedido.");
        return getOrderByIdInternal(orderId);
    }

    /** A refund/dispute holds delivery; stock and financial reversals require their own reviewed process. */
    public void holdProviderPaymentForReview(UUID orderId,String paymentId,String provider,String reason) {
        holdProviderPaymentForReview(orderId,paymentId,provider,reason,null);
    }
    public void holdProviderPaymentForReview(UUID orderId,String paymentId,String provider,String reason,BigDecimal refundedAmount) {
        if(!"MERCADOPAGO_SANDBOX".equals(provider) || paymentId==null || !com.gymvip.integration.MercadoPagoSandboxPolicy.testOrderId(paymentId))
            throw new IllegalArgumentException("Referencia de conciliación inválida.");
        var rows=jdbc.query("SELECT order_status FROM supplement_orders WHERE id=? FOR UPDATE",(r,n)->r.getString(1),orderId);
        if(rows.isEmpty())throw new ResourceNotFoundException("Pedido no encontrado.");
        boolean refunded=Set.of("refunded","charged_back").contains(reason);
        updateSql("UPDATE supplement_orders SET financial_review_required=true,payment_status=CASE WHEN ? THEN 'DEVUELTO' ELSE payment_status END,updated_at_utc=? WHERE id=?",refunded,now(),orderId);
        new OrderPaymentLedger(jdbc).review(orderId,provider,paymentId,reason,refundedAmount);
        recordOrderAudit(orderId,"GATEWAY_PAYMENT_REVIEW",rows.getFirst(),rows.getFirst(),provider,"Revisión financiera requerida: "+paymentId+" / "+reason);
    }

    /** Called only after a bound provider GET proves cancellation without refunds. Never resolves an independent review. */
    public boolean releaseConfirmedSandboxCancellationHold(UUID orderId,String paymentId) {
        if(!com.gymvip.integration.MercadoPagoSandboxPolicy.testOrderId(paymentId))
            throw new IllegalArgumentException("Referencia de conciliación inválida.");
        // Acquire the order lock before checking related observations, using a fresh statement snapshot after any wait.
        var rows=jdbc.query("SELECT id FROM supplement_orders WHERE id=? FOR UPDATE",(r,n)->r.getObject(1,UUID.class),orderId);
        if(rows.isEmpty())return false;
        String provider="MERCADOPAGO_SANDBOX";
        String expectedReview="Revisión financiera requerida: "+paymentId+" / cancel_requested";
        int released=updateSql("""
            UPDATE supplement_orders o SET financial_review_required=false,updated_at_utc=?
            WHERE o.id=? AND o.financial_review_required AND o.payment_environment='SANDBOX'
              AND o.payment_method='TARJETA_PASARELA' AND o.payment_status='PENDIENTE'
              AND o.order_status='CANCELADO' AND o.fulfillment_status='ANULADO' AND o.stock_released
              AND EXISTS (
                SELECT 1 FROM supplement_payment_links l JOIN branches b ON b.organization_id=l.organization_id
                WHERE l.order_id=o.id AND b.id=o.branch_id AND l.provider='MERCADOPAGO_SANDBOX'
                  AND l.provider_link_id=? AND l.amount_pen=o.total_pen AND l.status='EXPIRED'
                  AND EXISTS (SELECT 1 FROM supplement_gateway_commands c WHERE c.order_id=o.id
                    AND c.organization_id=l.organization_id AND c.kind='CANCEL' AND c.status='CONFIRMED'))
              AND EXISTS (SELECT 1 FROM supplement_order_audit a WHERE a.order_id=o.id
                AND a.action='GATEWAY_PAYMENT_REVIEW' AND a.actor=? AND a.details=?)
              AND NOT EXISTS (SELECT 1 FROM supplement_order_audit a WHERE a.order_id=o.id
                AND a.action='GATEWAY_PAYMENT_REVIEW' AND (a.actor IS DISTINCT FROM ? OR a.details IS DISTINCT FROM ?))
              AND NOT EXISTS (SELECT 1 FROM supplement_gateway_events e WHERE e.order_id=o.id AND e.result='REVIEW')
              AND NOT EXISTS (SELECT 1 FROM supplement_gateway_commands c WHERE c.order_id=o.id
                AND c.status IN ('REQUESTED','UNKNOWN','REVIEW'))
            """,now(),orderId,paymentId,provider,expectedReview,provider,expectedReview);
        if(released==1)recordOrderAudit(orderId,"GATEWAY_CANCEL_HOLD_RELEASED","CANCELADO","CANCELADO",provider,
                "Retención temporal de cancelación resuelta por GET verificado: "+paymentId);
        return released==1;
    }

    public OrderDetailDto rejectPayment(UUID orderId, PaymentRejectionRequest req, String adminActor) {
        var order = jdbc.query("""
            SELECT id, order_number, order_status, payment_status, payment_method, stock_reserved, stock_released, client_id,financial_review_required
            FROM supplement_orders
            WHERE id = ?
            FOR UPDATE
        """, (rs, n) -> Map.of(
                "order_number", rs.getString("order_number"),
                "order_status", rs.getString("order_status"),
                "payment_status", rs.getString("payment_status"),
                "payment_method", rs.getString("payment_method"),
                "stock_reserved", rs.getBoolean("stock_reserved"),
                "stock_released", rs.getBoolean("stock_released"),
                "client_id", rs.getObject("client_id", UUID.class),
                "financial_review_required",rs.getBoolean("financial_review_required")
        ), orderId);

        if (order.isEmpty()) throw new ResourceNotFoundException("Pedido no encontrado.");

        var data = order.get(0);
        boolean rejectable=("PAGADO_POR_VERIFICAR".equals(data.get("order_status")) && "EVIDENCIA_SUBIDA".equals(data.get("payment_status")))
                || ("PENDIENTE_PAGO".equals(data.get("order_status")) && "PENDIENTE".equals(data.get("payment_status")) && "EFECTIVO_MOSTRADOR".equals(data.get("payment_method")));
        if(!rejectable || Boolean.TRUE.equals(data.get("financial_review_required")) || Boolean.TRUE.equals(data.get("stock_released")))
            throw new ConflictException("Este pedido no admite rechazo de pago. Los cobros y devoluciones confirmados conservan su cierre propio.");
        if ("TARJETA_PASARELA".equals(data.get("payment_method")))
            throw new ConflictException("Un pedido de pasarela no se rechaza manualmente; revise su conciliación.");
        String currentOrderStatus = (String) data.get("order_status");
        boolean stockReserved = (boolean) data.get("stock_reserved");
        boolean stockReleased = (boolean) data.get("stock_released");
        UUID clientId = (UUID) data.get("client_id");

        // Liberar stock si estaba reservado y no liberado
        if (stockReserved && !stockReleased) {
            releaseStockForOrder(orderId, (String) data.get("order_number"), adminActor);
        }

        updateSql("""
            UPDATE supplement_orders
            SET order_status = 'RECHAZADO', payment_status = 'RECHAZADO',
                fulfillment_status = 'ANULADO', rejection_reason = ?, stock_released = true, updated_at_utc = ?
            WHERE id = ?
        """, req.reason().trim(), now(), orderId);

        recordOrderAudit(orderId, "PAYMENT_REJECTED", currentOrderStatus, "RECHAZADO", adminActor,
                "Pago rechazado: " + req.reason().trim());

        queueOutboxPush(clientId, "Aviso de Pago: Pedido " + data.get("order_number"),
                "Tu comprobante de pago fue observado: " + req.reason().trim());

        return getOrderByIdInternal(orderId);
    }

    // =========================================================================
    // 5. PREPARACIÓN Y EMISIÓN DE TICKET DE RETIRO
    // =========================================================================

    public OrderDetailDto markReadyForPickup(UUID orderId, String adminActor) {
        var order = jdbc.query("""
            SELECT id, order_number, order_status, payment_status, fulfillment_status,pickup_token,client_id,financial_review_required,pickup_token_issued_at_utc
            FROM supplement_orders
            WHERE id = ?
            FOR UPDATE
        """, (rs, n) -> Map.of(
                "order_number", rs.getString("order_number"),
                "payment_status", rs.getString("payment_status"),
                "fulfillment_status", rs.getString("fulfillment_status"),
                "pickup_token", rs.getString("pickup_token") != null ? rs.getString("pickup_token") : "",
                "client_id", rs.getObject("client_id", UUID.class),
                "order_status",rs.getString("order_status"),"financial_review_required",rs.getBoolean("financial_review_required"),
                "issued_at",rs.getTimestamp("pickup_token_issued_at_utc")!=null?rs.getTimestamp("pickup_token_issued_at_utc").toLocalDateTime().toInstant(ZoneOffset.UTC):Instant.EPOCH
        ), orderId);

        if (order.isEmpty()) throw new ResourceNotFoundException("Pedido no encontrado.");

        var data = order.get(0);
        String paymentStatus = (String) data.get("payment_status");
        if (!"VERIFICADO".equalsIgnoreCase(paymentStatus) || Boolean.TRUE.equals(data.get("financial_review_required"))
                || !Set.of("CONFIRMADO_PREPARACION","LISTO_PARA_RETIRO").contains(data.get("order_status"))) {
            throw new ConflictException("No se puede marcar listo para retiro un pedido cuyo pago no ha sido verificado.");
        }

        String existingToken = (String) data.get("pickup_token");
        boolean expired=!((Instant)data.get("issued_at")).plus(7,ChronoUnit.DAYS).isAfter(now());
        if(!expired && !existingToken.isBlank() && "LISTO_PARA_RETIRO".equals(data.get("order_status")))return getOrderByIdInternal(orderId);
        String pickupToken = existingToken.isBlank() || expired ? generateSecureToken("rtk_", 18) : existingToken;
        UUID clientId = (UUID) data.get("client_id");

        updateSql("""
            UPDATE supplement_orders
            SET order_status = 'LISTO_PARA_RETIRO', fulfillment_status = 'LISTO',
                pickup_token = ?, pickup_token_issued_at_utc = ?,
                updated_at_utc = ?
            WHERE id = ?
        """, pickupToken, now(), now(), orderId);

        recordOrderAudit(orderId, expired && !existingToken.isBlank()?"PICKUP_TICKET_REISSUED":"ORDER_READY_FOR_PICKUP", (String)data.get("order_status"), "LISTO_PARA_RETIRO", adminActor,
                "Pedido empaquetado y listo para retiro en mostrador.");

        queueOutboxPush(clientId, "¡Pedido Listo para Retiro!",
                "Tu pedido " + data.get("order_number") + " está listo. Acércate a recepción y presenta tu código QR de retiro.");

        return getOrderByIdInternal(orderId);
    }

    @Transactional(readOnly = true)
    public PickupTicketDto getPickupTicket(String userEmail, UUID orderId) {
        UUID accountId = getAccountIdByEmail(userEmail);

        var order = jdbc.query("""
            SELECT o.id, o.order_number, o.order_status, o.payment_status, o.fulfillment_status,
                   o.total_pen, o.pickup_token, o.pickup_token_issued_at_utc, o.pickup_token_consumed_at_utc,
                   c.first_name, c.last_name,o.financial_review_required,o.payment_environment,
                   g.name AS organization_name,b.name AS branch_name
            FROM supplement_orders o
            JOIN clients c ON c.id = o.client_id
            JOIN branches b ON b.id=o.branch_id JOIN organizations g ON g.id=b.organization_id
            WHERE o.id = ? AND o.account_id = ?
        """, (row, n) -> {
            String payStatus = row.getString("payment_status");
            String fulfillStatus = row.getString("fulfillment_status");
            String pickupToken = row.getString("pickup_token");

            if (!"VERIFICADO".equalsIgnoreCase(payStatus) || !"LISTO".equalsIgnoreCase(fulfillStatus)
                    || !"LISTO_PARA_RETIRO".equals(row.getString("order_status")) || row.getBoolean("financial_review_required")
                    || row.getTimestamp("pickup_token_issued_at_utc")==null
                    || !row.getTimestamp("pickup_token_issued_at_utc").toLocalDateTime().toInstant(ZoneOffset.UTC).plus(7,ChronoUnit.DAYS).isAfter(now())
                    || pickupToken == null || pickupToken.isBlank()) {
                throw new ConflictException("El ticket de retiro solo está disponible cuando el pago está verificado y el pedido está listo para entrega.");
            }

            String orderNumber = row.getString("order_number");
            String clientName = row.getString("first_name") + " " + row.getString("last_name");
            BigDecimal total = row.getBigDecimal("total_pen");
            String orderStatus = row.getString("order_status");
            String issuedAt = row.getTimestamp("pickup_token_issued_at_utc") != null
                    ? row.getTimestamp("pickup_token_issued_at_utc").toLocalDateTime().toInstant(ZoneOffset.UTC).toString() : now().toString();
            var consumedTs = row.getTimestamp("pickup_token_consumed_at_utc");
            boolean isConsumed = consumedTs != null;
            String consumedAt = isConsumed ? consumedTs.toLocalDateTime().toInstant(ZoneOffset.UTC).toString() : null;

            List<OrderItemDto> items = getOrderItems(orderId);

            return new PickupTicketDto(
                    orderNumber,
                    pickupToken,
                    clientName,
                    "SOCIO ACREDITADO",
                    items,
                    total,
                    orderStatus,
                    payStatus,
                    fulfillStatus,
                    issuedAt,
                    isConsumed,
                    consumedAt,
                    "Presente este código QR en el mostrador de recepción del gimnasio para reclamar sus suplementos.",
                    "Este ticket es una credencial de entrega física y no constituye comprobante de pago electrónico SUNAT.",
                    row.getString("organization_name"),row.getString("branch_name"),
                    Instant.parse(issuedAt).plus(7,ChronoUnit.DAYS).toString(),row.getString("payment_environment")
            );
        }, orderId, accountId);
        if (order.isEmpty()) throw new ResourceNotFoundException("Pedido no encontrado.");
        return order.get(0);
    }

    // =========================================================================
    // 6. INSPECCIÓN Y ENTREGA ATÓMICA DE RETIRO
    // =========================================================================

    @Transactional(readOnly = true)
    public PickupTicketDto inspectPickupToken(String token) {
        if (token == null || token.isBlank()) throw new ConflictException("Token de retiro no provisto.");

        var rows = jdbc.query("""
            SELECT o.id, o.order_number, o.order_status, o.payment_status, o.fulfillment_status,
                   o.total_pen, o.pickup_token, o.pickup_token_issued_at_utc, o.pickup_token_consumed_at_utc,
                   c.first_name, c.last_name, c.member_code,o.payment_environment,
                   g.name AS organization_name,b.name AS branch_name
            FROM supplement_orders o
            JOIN clients c ON c.id = o.client_id
            JOIN branches b ON b.id=o.branch_id JOIN organizations g ON g.id=b.organization_id
            WHERE o.pickup_token = ?
        """, (row, n) -> {
            UUID orderId = row.getObject("id", UUID.class);
            String orderNumber = row.getString("order_number");
            String clientName = row.getString("first_name") + " " + row.getString("last_name");
            String memberCode = row.getString("member_code");
            BigDecimal total = row.getBigDecimal("total_pen");
            String orderStatus = row.getString("order_status");
            String payStatus = row.getString("payment_status");
            String fulfillStatus = row.getString("fulfillment_status");
            String issuedAt = row.getTimestamp("pickup_token_issued_at_utc") != null
                    ? row.getTimestamp("pickup_token_issued_at_utc").toLocalDateTime().toInstant(ZoneOffset.UTC).toString() : "";
            var consumedTs = row.getTimestamp("pickup_token_consumed_at_utc");
            boolean isConsumed = consumedTs != null;
            String consumedAt = isConsumed ? consumedTs.toLocalDateTime().toInstant(ZoneOffset.UTC).toString() : null;

            List<OrderItemDto> items = getOrderItems(orderId);

            return new PickupTicketDto(
                    orderNumber,
                    token.trim(),
                    clientName,
                    "CÓDIGO: " + memberCode,
                    items,
                    total,
                    orderStatus,
                    payStatus,
                    fulfillStatus,
                    issuedAt,
                    isConsumed,
                    consumedAt,
                    "Verifique la identidad del socio y los suplementos listados antes de pulsar Confirmar Entrega.",
                    "Este ticket es de control interno y no reemplaza comprobantes tributarios.",
                    row.getString("organization_name"),row.getString("branch_name"),
                    issuedAt.isBlank()?null:Instant.parse(issuedAt).plus(7,ChronoUnit.DAYS).toString(),row.getString("payment_environment")
            );
        }, token.trim());
        if (rows.isEmpty()) throw new ResourceNotFoundException("Ticket de retiro no válido o no encontrado en el servidor.");
        return rows.get(0);
    }

    public OrderDetailDto fulfillOrderDelivery(String token, String adminActor, String notes) {
        if (token == null || token.isBlank()) throw new ConflictException("Token de retiro no provisto.");

        var rows = jdbc.query("""
            SELECT id, order_number, order_status, payment_status, fulfillment_status,
                   pickup_token_consumed_at_utc,client_id,financial_review_required,pickup_token_issued_at_utc
            FROM supplement_orders
            WHERE pickup_token = ?
            FOR UPDATE
        """, (rs, n) -> Map.of(
                "id", rs.getObject("id", UUID.class),
                "order_number", rs.getString("order_number"),
                "order_status", rs.getString("order_status"),
                "payment_status", rs.getString("payment_status"),
                "fulfillment_status", rs.getString("fulfillment_status"),
                "consumed_at", rs.getTimestamp("pickup_token_consumed_at_utc") != null,
                "client_id", rs.getObject("client_id", UUID.class),
                "financial_review_required",rs.getBoolean("financial_review_required"),
                "issued_at",rs.getTimestamp("pickup_token_issued_at_utc")!=null?rs.getTimestamp("pickup_token_issued_at_utc").toLocalDateTime().toInstant(ZoneOffset.UTC):Instant.EPOCH
        ), token.trim());

        if (rows.isEmpty()) throw new ResourceNotFoundException("Ticket de retiro no encontrado.");

        var data = rows.get(0);
        UUID orderId = (UUID) data.get("id");
        String orderNumber = (String) data.get("order_number");
        String orderStatus = (String) data.get("order_status");
        String fulfillStatus = (String) data.get("fulfillment_status");
        boolean isConsumed = (boolean) data.get("consumed_at");
        UUID clientId = (UUID) data.get("client_id");

        if (isConsumed || "ENTREGADO".equalsIgnoreCase(fulfillStatus)) {
            throw new ConflictException("Este ticket de retiro ya fue consumido anteriormente. El pedido ya fue entregado.");
        }

        if (!"VERIFICADO".equalsIgnoreCase((String)data.get("payment_status"))
                || Boolean.TRUE.equals(data.get("financial_review_required"))
                || !"LISTO".equalsIgnoreCase(fulfillStatus) || !"LISTO_PARA_RETIRO".equalsIgnoreCase(orderStatus)) {
            throw new ConflictException("El pedido no se encuentra en estado LISTO_PARA_RETIRO (Estado: " + orderStatus + ")");
        }

        if(!((Instant)data.getOrDefault("issued_at",Instant.EPOCH)).plus(7,ChronoUnit.DAYS).isAfter(now()))
            throw new ConflictException("El ticket de retiro venció. Solicita su reemisión al personal autorizado.");

        updateSql("""
            UPDATE supplement_orders
            SET order_status = 'ENTREGADO', fulfillment_status = 'ENTREGADO',
                pickup_token_consumed_at_utc = ?, fulfilled_by = ?, fulfilled_at_utc = ?,
                updated_at_utc = ?
            WHERE id = ?
        """, now(), adminActor, now(), now(), orderId);

        recordOrderAudit(orderId, "ORDER_FULFILLED_DELIVERED", orderStatus, "ENTREGADO", adminActor,
                "Entrega física confirmada en mostrador por " + adminActor + ". " + (notes != null ? notes : ""));

        queueOutboxPush(clientId, "Entrega Exitosa: Pedido " + orderNumber,
                "Tu pedido ha sido entregado en el mostrador. ¡Gracias por entrenar con GYM VIP!");

        return getOrderByIdInternal(orderId);
    }

    // =========================================================================
    // 7. CANCELACIÓN Y LIBERACIÓN DE STOCK EXPIRADO
    // =========================================================================

    public OrderDetailDto cancelOrder(String userEmail, UUID orderId, String reason) {
        return cancelOrder(userEmail, orderId, reason, false);
    }

    /** Internal reconciliation only: the event must come from a bound, verified sandbox GET. */
    public OrderDetailDto cancelConfirmedSandboxOrder(UUID orderId, UUID eventId, String paymentId) {
        if (!com.gymvip.integration.MercadoPagoSandboxPolicy.testOrderId(paymentId))
            throw new ConflictException("La cancelación requiere conciliación verificada.");
        // Serialize with manual payment/fulfillment before examining the persisted proof.
        jdbc.query("SELECT id FROM supplement_orders WHERE id=? FOR UPDATE", (r,n)->r.getObject(1,UUID.class), orderId);
        var owners = jdbc.query("""
            SELECT a.email FROM supplement_orders o JOIN accounts a ON a.id=o.account_id
            JOIN branches b ON b.id=o.branch_id
            JOIN supplement_payment_links l ON l.order_id=o.id AND l.organization_id=b.organization_id
            JOIN supplement_gateway_events e ON e.order_id=o.id AND e.organization_id=b.organization_id
            WHERE o.id=? AND e.id=? AND e.provider_payment_id=? AND l.provider_link_id=e.provider_payment_id
              AND e.provider='MERCADOPAGO_SANDBOX' AND l.provider=e.provider AND l.status='EXPIRED'
              AND e.payment_status='canceled' AND e.refunded_amount_pen=0 AND e.result='PROCESSING'
              AND e.amount_pen=o.total_pen AND l.amount_pen=o.total_pen
              AND o.payment_environment='SANDBOX' AND o.payment_method='TARJETA_PASARELA'
              AND o.order_status='PENDIENTE_PAGO' AND o.payment_status='PENDIENTE'
            """, (r,n)->r.getString(1), orderId, eventId, paymentId);
        if (owners.size()!=1) throw new ConflictException("La cancelación requiere conciliación verificada.");
        // Keep any review hold. Its independent provenance is checked separately before release.
        return cancelOrder(owners.getFirst(), orderId, "Cancelación Orders sandbox verificada", true);
    }

    private OrderDetailDto cancelOrder(String userEmail, UUID orderId, String reason, boolean verifiedSandboxCancellation) {
        UUID accountId = getAccountIdByEmail(userEmail);

        var order = jdbc.query("""
            SELECT id, order_number, order_status, payment_status, payment_method, stock_reserved, stock_released,financial_review_required
            FROM supplement_orders
            WHERE id = ? AND account_id = ?
            FOR UPDATE
        """, (rs, n) -> Map.of(
                "order_number", rs.getString("order_number"),
                "order_status", rs.getString("order_status"),
                "payment_status", rs.getString("payment_status"),
                "payment_method", rs.getString("payment_method"),
                "stock_reserved", rs.getBoolean("stock_reserved"),
                "stock_released", rs.getBoolean("stock_released"),
                "financial_review_required",rs.getBoolean("financial_review_required")
        ), orderId, accountId);

        if (order.isEmpty()) throw new ResourceNotFoundException("Pedido no encontrado.");

        var data = order.get(0);
        if ("TARJETA_PASARELA".equals(data.get("payment_method"))) {
            Integer activeLinks = jdbc.queryForObject("""
                SELECT count(*) FROM supplement_payment_links
                WHERE order_id=? AND status IN ('CREATING','UNKNOWN','PENDING') AND expires_at_utc>?
            """, Integer.class, orderId, LocalDateTime.ofInstant(now(), ZoneOffset.UTC));
            if (activeLinks != null && activeLinks > 0)
                throw new ConflictException("Espere a que venza el enlace Culqi antes de cancelar el pedido.");
        }
        String currentStatus = (String) data.get("order_status");
        String paymentStatus = (String) data.get("payment_status");
        boolean stockReserved = (boolean) data.get("stock_reserved");
        boolean stockReleased = (boolean) data.get("stock_released");

        if (Set.of("VERIFICADO","DEVUELTO").contains(paymentStatus) || "ENTREGADO".equalsIgnoreCase(currentStatus)) {
            throw new ConflictException("No se puede cancelar un pedido con pago verificado o entregado.");
        }
        if (Boolean.TRUE.equals(data.get("financial_review_required")) && !verifiedSandboxCancellation) {
            throw new ConflictException("El pago está en revisión. Consulta su estado con el gimnasio antes de cancelar o volver a pagar.");
        }

        if (stockReserved && !stockReleased) {
            releaseStockForOrder(orderId, (String) data.get("order_number"), userEmail);
        }

        updateSql("""
            UPDATE supplement_orders
            SET order_status = 'CANCELADO', fulfillment_status = 'ANULADO', cancellation_reason = ?,
                stock_released = true, updated_at_utc = ?
            WHERE id = ?
        """, reason.trim(), now(), orderId);

        recordOrderAudit(orderId, "ORDER_CANCELLED", currentStatus, "CANCELADO", userEmail, "Cancelado por el usuario: " + reason.trim());

        return getOrderByIdInternal(orderId);
    }

    private void releaseStockForOrder(UUID orderId, String orderNumber, String actor) {
        var items = jdbc.query("""
            SELECT supplement_id, quantity FROM supplement_order_items WHERE order_id = ?
        """, (rs, n) -> Map.of(
                "supplement_id", rs.getObject("supplement_id", UUID.class),
                "quantity", rs.getInt("quantity")
        ), orderId);

        for (var it : items) {
            UUID supId = (UUID) it.get("supplement_id");
            int qty = (int) it.get("quantity");

            var sup = jdbc.query("SELECT stock FROM supplements WHERE id = ? FOR UPDATE", (rs, n) -> rs.getInt("stock"), supId);
            if (!sup.isEmpty()) {
                int prevStock = sup.get(0);
                int newStock = prevStock + qty;
                updateSql("UPDATE supplements SET stock = ?, availability = 'DISPONIBLE', updated_at_utc = ? WHERE id = ?",
                        newStock, now(), supId);

                updateSql("""
                    INSERT INTO supplement_stock_movements (id, supplement_id, movement_type, quantity, previous_stock, new_stock, reason, actor, created_at_utc)
                    VALUES (?, ?, 'ENTRADA', ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), supId, qty, prevStock, newStock, "LIBERACION_STOCK_" + orderNumber, actor, now());
            }
        }
    }

    public int releaseExpiredReservations() {
        return releaseExpiredReservations(null);
    }

    public int releaseExpiredReservations(com.gymvip.security.TenantScopeResolver.OperationalScope scope) {
        List<Map<String,Object>> expiredOrders;
        if(scope==null) expiredOrders = jdbc.query("""
            SELECT id, order_number FROM supplement_orders
            WHERE stock_reserved = true AND stock_released = false
              AND payment_status = 'PENDIENTE'
              AND reservation_expires_at_utc < ?
            FOR UPDATE SKIP LOCKED
        """, (rs, n) -> Map.of(
                "id", rs.getObject("id", UUID.class),
                "order_number", rs.getString("order_number")
        ), LocalDateTime.ofInstant(now(), ZoneOffset.UTC));
        else expiredOrders=jdbc.query("SELECT o.id,o.order_number "+OrderScopeGuard.SCOPED_FROM+"""
             AND o.stock_reserved=true AND o.stock_released=false
             AND o.payment_status='PENDIENTE' AND o.reservation_expires_at_utc < ?
             FOR UPDATE OF o SKIP LOCKED
            """,(rs,n)->Map.of("id",rs.getObject("id",UUID.class),"order_number",rs.getString("order_number")),
            scope.organizationId(),scope.branchId(),scope.branchId(),LocalDateTime.ofInstant(now(),ZoneOffset.UTC));

        int count = 0;
        for (var ord : expiredOrders) {
            UUID ordId = (UUID) ord.get("id");
            String ordNum = (String) ord.get("order_number");
            releaseStockForOrder(ordId, ordNum, "SISTEMA_RESERVA_EXPIRADA");
            updateSql("""
                UPDATE supplement_orders
                SET order_status = 'EXPIRADO', stock_released = true, updated_at_utc = ?
                WHERE id = ?
            """, now(), ordId);
            recordOrderAudit(ordId, "ORDER_EXPIRED", "PENDIENTE_PAGO", "EXPIRADO", "SISTEMA", "Reserva de 30 minutos vencida sin evidencia de pago.");
            count++;
        }
        return count;
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 60000, initialDelay = 15000)
    public void scheduledReleaseExpiredReservations() {
        try {
            releaseExpiredReservations();
        } catch (Exception ignored) {}
    }

    // =========================================================================
    // 8. CONSULTAS Y LISTADOS
    // =========================================================================

    @Transactional(readOnly = true)
    public OrderDetailDto getOrderForClient(String userEmail, UUID orderId) {
        UUID accountId = getAccountIdByEmail(userEmail);
        var belongs = jdbc.query("SELECT 1 FROM supplement_orders WHERE id = ? AND account_id = ?", (rs, n) -> true, orderId, accountId);
        if (belongs.isEmpty()) {
            throw new ResourceNotFoundException("Pedido no encontrado.");
        }
        return getOrderByIdInternal(orderId);
    }

    @Transactional(readOnly = true)
    public List<OrderDetailDto> listOrdersForClient(String userEmail) {
        UUID accountId = getAccountIdByEmail(userEmail);
        return jdbc.query("""
            SELECT id FROM supplement_orders WHERE account_id = ? ORDER BY created_at_utc DESC
        """, (rs, n) -> getOrderByIdInternal(rs.getObject("id", UUID.class)), accountId);
    }

    @Transactional(readOnly = true)
    public List<OrderDetailDto> listOrdersForAdmin(String statusFilter) {
        String sql = "SELECT id FROM supplement_orders";
        if (statusFilter != null && !statusFilter.isBlank() && !"TODOS".equalsIgnoreCase(statusFilter)) {
            sql += " WHERE order_status = ? ORDER BY created_at_utc DESC LIMIT 100";
            return jdbc.query(sql, (rs, n) -> getOrderByIdInternal(rs.getObject("id", UUID.class)),
                    statusFilter.trim().toUpperCase(Locale.ROOT));
        }
        sql += " ORDER BY created_at_utc DESC LIMIT 100";
        return jdbc.query(sql, (rs, n) -> getOrderByIdInternal(rs.getObject("id", UUID.class)));
    }

    @Transactional(readOnly = true)
    public OrderDetailDto getOrderById(UUID orderId) {
        return getOrderByIdInternal(orderId);
    }

    private OrderDetailDto getOrderByIdInternal(UUID orderId) {
        List<OrderItemDto> items = getOrderItems(orderId);
        var rows = jdbc.query("""
            SELECT o.id, o.order_number, o.client_id, c.first_name, c.last_name, c.member_code, c.phone,
                   o.order_status, o.payment_status, o.fulfillment_status,
                   o.subtotal_pen, o.discount_pen, o.total_pen, o.payment_method, o.payment_reference,
                   o.payment_evidence_url, o.payment_evidence_notes, o.payment_evidence_at_utc,
                   o.verified_by, o.verified_at_utc, o.verified_amount_pen, o.rejection_reason,
                   o.cancellation_reason, o.reservation_expires_at_utc, o.stock_reserved,
                   o.pickup_token IS NOT NULL AS has_pickup_token, o.fulfilled_by, o.fulfilled_at_utc,
                   o.customer_notes, o.created_at_utc,o.payment_environment,o.financial_review_required
            FROM supplement_orders o
            JOIN clients c ON c.id = o.client_id
            WHERE o.id = ?
        """, (r, n) -> {
            String clientName = r.getString("first_name") + " " + r.getString("last_name");
            String memberCode = r.getString("member_code");

            return new OrderDetailDto(
                    r.getObject("id", UUID.class),
                    r.getString("order_number"),
                    r.getObject("client_id", UUID.class),
                    clientName,
                    "CÓDIGO: " + memberCode,
                    r.getString("phone"),
                    r.getString("order_status"),
                    r.getString("payment_status"),
                    r.getString("fulfillment_status"),
                    r.getBigDecimal("subtotal_pen"),
                    r.getBigDecimal("discount_pen"),
                    r.getBigDecimal("total_pen"),
                    r.getString("payment_method"),
                    r.getString("payment_reference"),
                    r.getString("payment_evidence_url"),
                    r.getString("payment_evidence_notes"),
                    r.getTimestamp("payment_evidence_at_utc") != null ? r.getTimestamp("payment_evidence_at_utc").toLocalDateTime().toInstant(ZoneOffset.UTC).toString() : null,
                    r.getString("verified_by"),
                    r.getTimestamp("verified_at_utc") != null ? r.getTimestamp("verified_at_utc").toLocalDateTime().toInstant(ZoneOffset.UTC).toString() : null,
                    r.getBigDecimal("verified_amount_pen"),
                    r.getString("rejection_reason"),
                    r.getString("cancellation_reason"),
                    r.getTimestamp("reservation_expires_at_utc") != null ? r.getTimestamp("reservation_expires_at_utc").toLocalDateTime().toInstant(ZoneOffset.UTC).toString() : null,
                    r.getBoolean("stock_reserved"),
                    r.getBoolean("has_pickup_token"),
                    r.getString("fulfilled_by"),
                    r.getTimestamp("fulfilled_at_utc") != null ? r.getTimestamp("fulfilled_at_utc").toLocalDateTime().toInstant(ZoneOffset.UTC).toString() : null,
                    r.getString("customer_notes"),
                    r.getTimestamp("created_at_utc") != null ? r.getTimestamp("created_at_utc").toLocalDateTime().toInstant(ZoneOffset.UTC).toString() : now().toString(),
                    items,
                    r.getString("payment_environment"),r.getBoolean("financial_review_required")
            );
        }, orderId);
        if (rows.isEmpty()) throw new ResourceNotFoundException("Pedido no encontrado.");
        return rows.get(0);
    }

    private List<OrderItemDto> getOrderItems(UUID orderId) {
        return jdbc.query("""
            SELECT id, supplement_id, product_name, product_brand, product_presentation, product_flavor,
                   unit_regular_price_pen, unit_final_price_pen, applied_promotion_name, quantity, line_total_pen
            FROM supplement_order_items
            WHERE order_id = ?
            ORDER BY product_name ASC
        """, (rs, n) -> new OrderItemDto(
                rs.getObject("id", UUID.class),
                rs.getObject("supplement_id", UUID.class),
                rs.getString("product_name"),
                rs.getString("product_brand"),
                rs.getString("product_presentation"),
                rs.getString("product_flavor"),
                rs.getBigDecimal("unit_regular_price_pen"),
                rs.getBigDecimal("unit_final_price_pen"),
                rs.getString("applied_promotion_name"),
                rs.getInt("quantity"),
                rs.getBigDecimal("line_total_pen")
        ), orderId);
    }

    private void recordOrderAudit(UUID orderId, String action, String fromStatus, String toStatus, String actor, String details) {
        updateSql("""
            INSERT INTO supplement_order_audit (id, order_id, action, from_order_status, to_order_status, actor, details, created_at_utc)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
        """, UUID.randomUUID(), orderId, action, fromStatus, toStatus, actor, details, now());
    }

    private void queueOutboxPush(UUID clientId, String title, String message) {
        try {
            String idempotencyKey = "order_notice_" + UUID.randomUUID();
            updateSql("""
                INSERT INTO notification_outbox (id, idempotency_key, channel, recipient, title, payload, status)
                VALUES (?, ?, 'PUSH', ?, ?, ?, 'PENDING')
                ON CONFLICT (idempotency_key) DO NOTHING
            """, UUID.randomUUID(), idempotencyKey, clientId.toString(), title, message);
        } catch (Exception ignored) {}
    }
}
