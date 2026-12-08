package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.security.PermissionCatalog;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class OrderReconciliationService {
    private static final Set<String> READ=Set.of("SUPER_ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION","CAJERO","AUDITOR_EMPRESA","CONTADOR");
    private static final Set<String> MANAGE=Set.of("ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE");
    private static final Set<String> STATES=Set.of("ALL","RECORDED","REFUNDED","REVIEW","UNRECORDED","UNCLASSIFIED","PENDING","UNPAID_FINAL");
    private static final ZoneId LIMA=ZoneId.of("America/Lima");
    private final JdbcTemplate jdbc;private final TenantScopeResolver tenants;private final AuditService audit;private final Clock clock;private final boolean enabled;
    public OrderReconciliationService(JdbcTemplate jdbc,TenantScopeResolver tenants,AuditService audit,Clock clock,
            @Value("${GYMVIP_POS_SANDBOX_ENABLED:false}") boolean enabled) {this.jdbc=jdbc;this.tenants=tenants;this.audit=audit;this.clock=clock;this.enabled=enabled;}
    public record Item(UUID orderId,String number,String source,String environment,String orderStatus,String paymentStatus,String ledgerStatus,
            String method,BigDecimal expectedPen,UUID receiptId,String proof,String provider,String referenceMasked,BigDecimal recordedPen,
            BigDecimal refundedPen,String recordedAt,int revision,UUID movementId,String cashCode,boolean canLink,
            BigDecimal gatewayFeePen,BigDecimal merchantNetPen,String feeStatus,String gatewayStatus,String createdAt) {}
    public record Page(List<Item> items,int page,int size,boolean hasNext) {}
    public record Candidate(UUID id,String cashCode,String method,BigDecimal amountPen,String concept,String createdAt) {}
    public record Review(String reason,BigDecimal refundedPen,String observedAt) {}
    public record Detail(Item item,List<Review> reviews) {}
    public record LinkResult(UUID requestId,UUID orderId,UUID receiptId,UUID movementId,int revision) {}
    private record Access(Account actor,TenantScopeResolver.OperationalScope scope,boolean manage) {}
    private static final String SELECT="""
            SELECT o.id AS order_id,o.order_number,o.branch_id,o.order_status,o.payment_status,o.payment_environment,o.payment_method,
                o.total_pen,o.created_at_utc,o.financial_review_required,
                CASE WHEN p.order_id IS NULL THEN 'APP' ELSE 'POS' END AS source,
                r.id AS receipt_id,r.proof,r.provider,r.reference_masked,r.amount_pen,r.refunded_pen,r.recorded_at_utc,r.revision,
                r.status AS receipt_status,r.identity_hash,m.id AS movement_id,c.id AS cash_id,
                l.provider AS link_provider,l.provider_transaction_id,l.gateway_fee_pen,l.merchant_net_pen,l.financial_snapshot_status,l.status AS gateway_status,
                CASE WHEN o.financial_review_required OR (r.status='REVIEW' AND settled.id IS NULL) OR l.status='REVIEW' OR (l.status='PAID' AND o.payment_status<>'VERIFICADO') THEN 'REVIEW'
                    WHEN o.payment_environment<>'SANDBOX' THEN 'UNCLASSIFIED'
                    WHEN r.id IS NOT NULL AND r.refunded_pen=r.amount_pen THEN 'REFUNDED'
                    WHEN o.payment_status='VERIFICADO' AND r.id IS NOT NULL THEN 'RECORDED'
                    WHEN o.payment_status IN ('VERIFICADO','DEVUELTO') THEN 'UNRECORDED'
                    WHEN o.order_status IN ('CANCELADO','RECHAZADO','EXPIRADO') THEN 'UNPAID_FINAL' ELSE 'PENDING' END AS ledger_status
            FROM supplement_orders o JOIN branches b ON b.id=o.branch_id
            LEFT JOIN supplement_pos_commands p ON p.order_id=o.id
            LEFT JOIN order_payment_receipts r ON r.order_id=o.id
            LEFT JOIN order_return_settlements settled ON settled.receipt_id=r.id AND settled.receipt_revision_before=r.revision-1 AND settled.hold_released
            LEFT JOIN cash_movements m ON m.payment_receipt_id=r.id
            LEFT JOIN cash_registers c ON c.id=m.cash_register_id
            LEFT JOIN supplement_payment_links l ON l.order_id=o.id
            """;

    private Access access(Authentication auth,UUID organization,UUID branch,boolean write) {
        Account actor=tenants.resolveActor(auth);Set<String> roles=actor.getRoles().stream().map(PermissionCatalog::canonicalRole).collect(Collectors.toSet());
        if(Collections.disjoint(roles,READ) || roles.contains("SOPORTE_PLATAFORMA") || !authority(auth,"payments.read"))throw new AccessDeniedException("No tienes acceso a la conciliación financiera.");
        if(branch==null || roles.contains("SUPER_ADMIN") && organization==null)throw new IllegalArgumentException("Selecciona empresa y sede para consultar pagos.");
        var scope=tenants.operationalScopeForActor(actor,organization,branch);
        if(!branch.equals(scope.branchId()) || organization!=null && !organization.equals(scope.organizationId()))throw new AccessDeniedException("El ámbito no coincide con tu empresa y sede autorizadas.");
        boolean manage=enabled && !roles.contains("SUPER_ADMIN") && !Collections.disjoint(roles,MANAGE) && authority(auth,"payments.create") && authority(auth,"orders.dispatch")
                && (!roles.contains("GERENTE_SEDE") || branch.equals(actor.getPrimaryBranchId()));
        if(write && !manage)throw new AccessDeniedException("Solo un gerente autorizado puede vincular movimientos en el piloto.");
        return new Access(actor,scope,manage);
    }
    private static boolean authority(Authentication auth,String permission){return auth.getAuthorities().stream().anyMatch(a->a.getAuthority().equals(permission));}
    @Transactional(readOnly=true)
    public Page list(Authentication auth,UUID organization,UUID branch,LocalDate from,LocalDate until,String state,String source,String query,int page,int size) {
        var access=access(auth,organization,branch,false);
        LocalDate today=LocalDate.now(clock.withZone(LIMA));from=from==null?today.minusDays(7):from;until=until==null?today:until;
        state=state==null?"ALL":state;source=source==null?"ALL":source;query=query==null?"":query.trim().toUpperCase(Locale.ROOT);
        if(from.getYear()<1900 || until.getYear()>2100 || until.isBefore(from) || ChronoUnit.DAYS.between(from,until)>92 || !STATES.contains(state) || !Set.of("ALL","APP","POS").contains(source)
                || !query.matches("[A-Z0-9-]{0,40}") || page<0 || page>5000 || size<1 || size>50)throw new IllegalArgumentException("Revisa filtros y fechas: hasta 93 días y 50 registros por página.");
        var start=LocalDateTime.ofInstant(from.atStartOfDay(LIMA).toInstant(),ZoneOffset.UTC);
        var end=LocalDateTime.ofInstant(until.plusDays(1).atStartOfDay(LIMA).toInstant(),ZoneOffset.UTC);
        String sql="SELECT * FROM ("+SELECT+" WHERE b.organization_id=? AND b.id=? AND o.created_at_utc>=? AND o.created_at_utc<?) scoped "
                +"WHERE (?='ALL' OR ledger_status=?) AND (?='ALL' OR source=?) AND (?='' OR upper(order_number) LIKE ?) ORDER BY created_at_utc DESC,order_id DESC LIMIT ? OFFSET ?";
        var rows=jdbc.query(sql,(rs,n)->map(rs,access.manage()),access.scope().organizationId(),branch,start,end,state,state,source,source,query,"%"+query+"%",size+1,page*size);
        return new Page(rows.stream().limit(size).toList(),page,size,rows.size()>size);
    }
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Detail detail(Authentication auth,UUID organization,UUID branch,UUID id) {
        var access=access(auth,organization,branch,false);
        Item item=jdbc.query(SELECT+" WHERE o.id=? AND b.organization_id=? AND b.id=?",(rs,n)->map(rs,access.manage()),id,access.scope().organizationId(),branch)
                .stream().findFirst().orElseThrow(()->new ResourceNotFoundException("Pedido no disponible en este ámbito."));
        var reviews=item.receiptId()==null?List.<Review>of():jdbc.query("SELECT reason,refunded_pen,observed_at_utc FROM order_payment_receipt_reviews WHERE receipt_id=? ORDER BY observed_at_utc DESC,id DESC LIMIT 30",
                (rs,n)->new Review(reviewReason(rs.getString(1)),rs.getBigDecimal(2),utc(rs,"observed_at_utc")),item.receiptId());
        return new Detail(item,reviews);
    }
    @Transactional(readOnly=true)
    public List<Candidate> candidates(Authentication auth,UUID organization,UUID branch,UUID orderId) {
        var access=access(auth,organization,branch,false);
        if(!authority(auth,"orders.dispatch"))throw new AccessDeniedException("No tienes permiso de gestión de pedidos.");
        var order=contextOrder(access,orderId,false);
        if(!"SANDBOX".equals(order.get("payment_environment")) || Boolean.TRUE.equals(order.get("financial_review_required")))return List.of();
        String method=OrderPaymentLedger.method((String)order.get("payment_method"));
        return jdbc.query("""
                SELECT m.id,c.id AS cash_id,m.payment_method,m.amount_pen,m.concept,m.created_at_utc
                FROM cash_movements m JOIN cash_registers c ON c.id=m.cash_register_id
                WHERE m.branch_id=? AND c.organization_id=? AND c.branch_id=m.branch_id AND c.status='ABIERTA' AND c.payment_environment='SANDBOX'
                    AND m.source_module='CAJA_MANUAL' AND m.movement_type='INGRESO' AND m.payment_receipt_id IS NULL
                    AND m.reverses_id IS NULL AND m.amount_pen=? AND m.payment_method=?
                    AND NOT EXISTS(SELECT 1 FROM cash_movements r WHERE r.reverses_id=m.id)
                    AND (m.reference_id IS NULL OR trim(m.reference_id)='' OR upper(trim(m.reference_id)) IN (upper(?),upper(?),upper(?)))
                    AND (? OR m.cash_register_id=?) ORDER BY m.created_at_utc DESC,m.id DESC LIMIT 50
                """,(rs,n)->new Candidate(rs.getObject(1,UUID.class),code(rs.getObject(2,UUID.class)),rs.getString(3),rs.getBigDecimal(4),rs.getString(5),utc(rs,"created_at_utc")),
                branch,access.scope().organizationId(),order.get("total_pen"),method,order.get("order_number"),orderId.toString(),order.get("payment_reference"),order.get("cash_register_id")==null,order.get("cash_register_id"));
    }
    private Map<String,Object> contextOrder(Access access,UUID id,boolean lock) {
        return jdbc.queryForList("""
                SELECT o.*,b.organization_id,p.cash_register_id,CASE WHEN p.order_id IS NULL THEN 'APP' ELSE 'POS' END AS source,
                    r.id AS receipt_id,r.revision AS receipt_revision,r.status AS receipt_status
                FROM supplement_orders o JOIN branches b ON b.id=o.branch_id
                LEFT JOIN supplement_pos_commands p ON p.order_id=o.id LEFT JOIN order_payment_receipts r ON r.order_id=o.id
                WHERE o.id=? AND b.organization_id=? AND b.id=?
                """+(lock?" FOR UPDATE OF o":""),id,access.scope().organizationId(),access.scope().branchId()).stream().findFirst()
                .orElseThrow(()->new ResourceNotFoundException("Pedido no disponible en este ámbito."));
    }
    @Transactional
    public LinkResult link(Authentication auth,UUID organization,UUID branch,UUID orderId,UUID request,UUID movement,int revision,String reason) {
        var access=access(auth,organization,branch,true);contextOrder(access,orderId,false);
        if(request==null || movement==null || revision<0 || reason==null || reason.trim().length()<5 || reason.trim().length()>250 || reason.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Selecciona el movimiento y registra un motivo válido de 5 a 250 caracteres.");
        reason=reason.trim();String hash=OrderPaymentLedger.hash(organization+"|"+branch+"|"+orderId+"|"+movement+"|"+revision+"|"+reason);
        jdbc.update("INSERT INTO order_reconciliation_commands(actor_account_id,request_id,payload_hash,order_id) VALUES (?,?,?,?) ON CONFLICT DO NOTHING",access.actor().getId(),request,hash,orderId);
        var command=jdbc.queryForList("SELECT * FROM order_reconciliation_commands WHERE actor_account_id=? AND request_id=? FOR UPDATE",access.actor().getId(),request).getFirst();
        if(!hash.equals(command.get("payload_hash")))throw new ConflictException("El intento corresponde a otra conciliación. Recupera sus datos originales.");
        if(command.get("receipt_id")!=null)return new LinkResult(request,orderId,(UUID)command.get("receipt_id"),(UUID)command.get("movement_id"),((Number)command.get("result_revision")).intValue());
        var order=contextOrder(access,orderId,true);UUID receipt=(UUID)order.get("receipt_id");
        if(receipt==null || !"VERIFICADO".equals(order.get("payment_status")) || !"RECORDED".equals(order.get("receipt_status"))
                || Boolean.TRUE.equals(order.get("financial_review_required")) || ((Number)order.get("receipt_revision")).intValue()!=revision)
            throw new ConflictException("Actualiza el pago y su revisión antes de vincular un movimiento.");
        if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM cash_movements WHERE payment_receipt_id=?)",Boolean.class,receipt)))
            throw new ConflictException("El pago ya tiene un movimiento de caja vinculado.");
        new OrderPaymentLedger(jdbc).linkManual(receipt,order,movement,auth.getName());
        int current=jdbc.queryForObject("SELECT revision FROM order_payment_receipts WHERE id=?",Integer.class,receipt);
        audit.recordEvent(auth.getName(),"RECONCILE_ORDER_MOVEMENT","OrderPaymentReceipt",receipt.toString(),"Vínculo de movimiento existente; motivo="+reason);
        jdbc.update("UPDATE order_reconciliation_commands SET receipt_id=?,movement_id=?,result_revision=? WHERE actor_account_id=? AND request_id=?",receipt,movement,current,access.actor().getId(),request);
        return new LinkResult(request,orderId,receipt,movement,current);
    }

    private static Item map(ResultSet rs,boolean manage)throws SQLException {
        UUID receipt=rs.getObject("receipt_id",UUID.class),movement=rs.getObject("movement_id",UUID.class);
        BigDecimal fee=null,net=null;String feeStatus="PENDING_RECONCILIATION";
        String provider=rs.getString("provider"),transaction=rs.getString("provider_transaction_id");
        if(receipt!=null && "PROVIDER_VERIFIED".equals(rs.getString("proof")) && provider!=null && provider.equals(rs.getString("link_provider"))
                && transaction!=null && OrderPaymentLedger.hash(transaction).equals(rs.getString("identity_hash"))
                && "PROVIDER_REPORTED".equals(rs.getString("financial_snapshot_status"))) {
            BigDecimal candidateFee=rs.getBigDecimal("gateway_fee_pen"),candidateNet=rs.getBigDecimal("merchant_net_pen");
            if(candidateFee!=null && candidateNet!=null && candidateFee.signum()>=0 && candidateNet.signum()>=0
                    && candidateFee.add(candidateNet).compareTo(rs.getBigDecimal("amount_pen"))==0) {fee=candidateFee;net=candidateNet;feeStatus="PROVIDER_REPORTED";}
        }
        String state=rs.getString("ledger_status");
        return new Item(rs.getObject("order_id",UUID.class),rs.getString("order_number"),rs.getString("source"),rs.getString("payment_environment"),
                rs.getString("order_status"),rs.getString("payment_status"),state,OrderPaymentLedger.method(rs.getString("payment_method")),rs.getBigDecimal("total_pen"),receipt,
                rs.getString("proof"),provider,rs.getString("reference_masked"),rs.getBigDecimal("amount_pen"),rs.getBigDecimal("refunded_pen"),utc(rs,"recorded_at_utc"),
                receipt==null?0:rs.getInt("revision"),movement,code(rs.getObject("cash_id",UUID.class)),manage && "RECORDED".equals(state) && receipt!=null && movement==null,
                fee,net,feeStatus,rs.getString("gateway_status"),utc(rs,"created_at_utc"));
    }
    private static String utc(ResultSet rs,String name)throws SQLException {var value=rs.getTimestamp(name);return value==null?null:value.toLocalDateTime().atOffset(ZoneOffset.UTC).toString();}
    private static String code(UUID id){return id==null?null:"CAJ-"+id.toString().substring(0,8).toUpperCase(Locale.ROOT);}
    private static String reviewReason(String raw){return Set.of("refunded","charged_back","in_mediation","multiple_payments","refund_requested","cancel_requested","manual_refund").contains(raw)?raw:"OTHER";}
}
