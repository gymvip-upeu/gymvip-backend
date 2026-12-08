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
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import java.util.stream.Collectors;

@Service
@Transactional
public class CashRegisterService {
    private static final Set<String> READ=Set.of("SUPER_ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION","CAJERO","AUDITOR_EMPRESA","CONTADOR");
    private static final Set<String> WRITE=Set.of("ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION","CAJERO");
    private static final Set<String> MANAGERS=Set.of("ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE");
    public static final Set<String> METHODS=Set.of("EFECTIVO","YAPE","PLIN","TRANSFERENCIA","TARJETA");
    private final JdbcTemplate jdbc;
    private final TenantScopeResolver tenants;
    private final AuditService audit;
    private final boolean enabled;
    public CashRegisterService(JdbcTemplate jdbc,TenantScopeResolver tenants,AuditService audit,
            @Value("${GYMVIP_POS_SANDBOX_ENABLED:false}") boolean enabled) {
        this.jdbc=jdbc;this.tenants=tenants;this.audit=audit;this.enabled=enabled;
    }
    public record Register(UUID id,UUID branchId,String code,String environment,String status,int revision,BigDecimal openingPen,
            BigDecimal expectedCashPen,BigDecimal declaredCashPen,BigDecimal variancePen,String varianceReason,String openedAt,String closedAt) {}
    public record Movement(UUID id,String type,String method,String source,BigDecimal amountPen,String concept,String reference,
            String createdAt,UUID reversesId,boolean reversed,boolean paymentLinked,boolean refundLinked) {}
    public record MethodTotal(String method,BigDecimal incomePen,BigDecimal expensePen,BigDecimal netPen) {}
    public record PendingPosOrder(UUID id,String number,BigDecimal totalPen,String expiresAt) {}
    public record Detail(Register register,List<Movement> movements,List<MethodTotal> totals,boolean hasMore,int pendingPosOrders,List<PendingPosOrder> assignablePosOrders) {}
    public record Result(UUID requestId,UUID registerId,UUID movementId,String status,int revision) {}
    public record Capabilities(boolean sandboxEnabled,boolean canOperate,boolean canReverse,boolean canExport) {}
    public record Page(List<Register> items,Capabilities capabilities) {}
    private record Access(Account actor,TenantScopeResolver.OperationalScope scope) {}
    private record Command(String hash,UUID registerId,UUID movementId,String status,Integer revision) {}

    private Access authorize(Authentication auth,UUID organization,UUID branch,boolean write,boolean manager) {
        Account actor=tenants.resolveActor(auth);
        Set<String> roles=actor.getRoles().stream().map(PermissionCatalog::canonicalRole).collect(Collectors.toSet());
        if(Collections.disjoint(roles,write?WRITE:READ) || roles.contains("SOPORTE_PLATAFORMA")
                || write && (roles.contains("SUPER_ADMIN") || !enabled)
                || manager && Collections.disjoint(roles,MANAGERS)
                || auth.getAuthorities().stream().noneMatch(a->a.getAuthority().equals(write?"payments.create":"payments.read")))
            throw new AccessDeniedException("Esta cuenta no puede realizar la operación de caja en este entorno.");
        if(branch==null) throw new IllegalArgumentException("Selecciona una sede para consultar su caja.");
        if(roles.contains("SUPER_ADMIN") && organization==null) throw new IllegalArgumentException("Selecciona una empresa para consultar su caja.");
        if(write && roles.contains("GERENTE_SEDE") && !Objects.equals(branch,actor.getPrimaryBranchId()))
            throw new AccessDeniedException("La operación de caja está restringida a tu sede asignada.");
        var selected=tenants.operationalScopeForActor(actor,organization,branch);
        if(!branch.equals(selected.branchId()) || organization!=null && !organization.equals(selected.organizationId()))
            throw new AccessDeniedException("El ámbito solicitado no coincide con tu empresa y sede autorizadas.");
        return new Access(actor,selected);
    }
    @Transactional(readOnly=true)
    public Page list(Authentication auth,UUID organization,UUID branch) {
        var access=authorize(auth,organization,branch,false,false);
        var items=jdbc.query("SELECT * FROM cash_registers WHERE organization_id=? AND branch_id=? ORDER BY (status='ABIERTA') DESC,opened_at_utc DESC,id DESC LIMIT 40",
                CashRegisterService::mapRegister,access.scope().organizationId(),access.scope().branchId());
        Set<String> roles=access.actor().getRoles().stream().map(PermissionCatalog::canonicalRole).collect(Collectors.toSet());
        boolean operate=enabled && !roles.contains("SUPER_ADMIN") && !roles.contains("SOPORTE_PLATAFORMA") && !Collections.disjoint(roles,WRITE)
                && auth.getAuthorities().stream().anyMatch(a->a.getAuthority().equals("payments.create"))
                && (!roles.contains("GERENTE_SEDE") || branch.equals(access.actor().getPrimaryBranchId()));
        return new Page(items,new Capabilities(enabled,operate,operate && !Collections.disjoint(roles,MANAGERS),
                auth.getAuthorities().stream().anyMatch(a->a.getAuthority().equals("reports.export"))));
    }
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Detail detail(Authentication auth,UUID organization,UUID branch,UUID id) {
        var access=authorize(auth,organization,branch,false,false);
        Register register=load(access,id,false);
        var movements=movements(id,201);
        var totals=jdbc.query("""
                SELECT payment_method,COALESCE(SUM(amount_pen) FILTER(WHERE movement_type='INGRESO'),0) AS income,
                    COALESCE(SUM(amount_pen) FILTER(WHERE movement_type='EGRESO'),0) AS expense
                FROM cash_movements WHERE cash_register_id=? GROUP BY payment_method ORDER BY payment_method
                """,(rs,n)->new MethodTotal(rs.getString(1),rs.getBigDecimal(2),rs.getBigDecimal(3),rs.getBigDecimal(2).subtract(rs.getBigDecimal(3))),id);
        int pending=jdbc.queryForObject("SELECT COUNT(*) FROM supplement_pos_commands p JOIN supplement_orders o ON o.id=p.order_id WHERE p.cash_register_id=? AND o.order_status='PENDIENTE_PAGO' AND o.payment_status='PENDIENTE'",Integer.class,id);
        var assignable=jdbc.query("""
                SELECT o.id,o.order_number,o.total_pen,o.reservation_expires_at_utc
                FROM supplement_pos_commands p JOIN supplement_orders o ON o.id=p.order_id
                LEFT JOIN cash_registers previous ON previous.id=p.cash_register_id
                WHERE o.branch_id=? AND o.payment_environment='SANDBOX' AND o.payment_method='EFECTIVO_MOSTRADOR'
                    AND o.order_status='PENDIENTE_PAGO' AND o.payment_status='PENDIENTE' AND NOT o.stock_released
                    AND NOT o.financial_review_required AND o.reservation_expires_at_utc>(CURRENT_TIMESTAMP AT TIME ZONE 'UTC')
                    AND (p.cash_register_id IS NULL OR previous.status='CERRADA')
                ORDER BY o.created_at_utc,o.id LIMIT 50
                """,(rs,n)->new PendingPosOrder(rs.getObject(1,UUID.class),rs.getString(2),rs.getBigDecimal(3),utc(rs,"reservation_expires_at_utc")),branch);
        return new Detail(register,movements.stream().limit(200).toList(),totals,movements.size()>200,pending,assignable);
    }
    private Register load(Access access,UUID id,boolean lock) {
        return jdbc.query("SELECT * FROM cash_registers WHERE id=? AND organization_id=? AND branch_id=?"+(lock?" FOR UPDATE":""),
                CashRegisterService::mapRegister,id,access.scope().organizationId(),access.scope().branchId()).stream().findFirst()
                .orElseThrow(()->new ResourceNotFoundException("Caja no encontrada en esta empresa y sede."));
    }
    private List<Movement> movements(UUID id,int limit) {
        return jdbc.query("""
                SELECT m.*,o.order_number AS linked_order,EXISTS(SELECT 1 FROM cash_movements r WHERE r.reverses_id=m.id) AS reversed
                FROM cash_movements m LEFT JOIN order_payment_refunds f ON f.id=m.payment_refund_id
                LEFT JOIN order_payment_receipts pr ON pr.id=COALESCE(m.payment_receipt_id,f.receipt_id)
                LEFT JOIN supplement_orders o ON o.id=pr.order_id OR (m.source_module IN ('POS_SANDBOX','APP_ORDER_SANDBOX','ORDER_REFUND_SANDBOX') AND o.id::text=m.reference_id)
                WHERE m.cash_register_id=? ORDER BY m.created_at_utc DESC,m.id DESC LIMIT ?
                """,(rs,n)->new Movement(rs.getObject("id",UUID.class),rs.getString("movement_type"),rs.getString("payment_method"),rs.getString("source_module"),
                    rs.getBigDecimal("amount_pen"),rs.getString("concept"),rs.getString("linked_order")!=null?rs.getString("linked_order"):publicReference(rs.getString("reference_id")),
                    utc(rs,"created_at_utc"),rs.getObject("reverses_id",UUID.class),rs.getBoolean("reversed"),rs.getObject("payment_receipt_id")!=null,rs.getObject("payment_refund_id")!=null),id,limit);
    }
    public Result open(Authentication auth,UUID organization,UUID branch,UUID requestId,BigDecimal opening,String notes) {
        var access=authorize(auth,organization,branch,true,false);opening=money(opening,true);notes=text(notes,0,400,"observación");
        String hash=hash("OPEN",access.scope().organizationId(),branch,opening,notes);
        Result replay=begin(access,requestId,hash);if(replay!=null) return replay;
        jdbc.queryForList("SELECT id FROM branches WHERE id=? AND status='ACTIVO' FOR UPDATE",branch).stream().findFirst()
                .orElseThrow(()->new ConflictException("La sede no está activa."));
        if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM cash_registers WHERE branch_id=? AND status='ABIERTA')",Boolean.class,branch)))
            throw new ConflictException("Ya existe una caja abierta. Revisa su cierre antes de abrir otra.");
        UUID id=UUID.randomUUID();
        jdbc.update("""
                INSERT INTO cash_registers(id,organization_id,branch_id,opened_by,opening_amount_pen,expected_closing_pen,status,notes,payment_environment,opened_at_utc)
                VALUES (?,?,?,?,?,?,'ABIERTA',?,'SANDBOX',(CURRENT_TIMESTAMP AT TIME ZONE 'UTC'))
                """,id,access.scope().organizationId(),branch,auth.getName(),opening,opening,notes);
        audit.recordEvent(auth.getName(),"OPEN_SANDBOX_CASH","CashRegister",id.toString(),"Apertura de caja de prueba.");
        return finish(access,requestId,new Result(requestId,id,null,"ABIERTA",0));
    }
    public Result movement(Authentication auth,UUID organization,UUID branch,UUID id,UUID requestId,int revision,
            String type,String method,BigDecimal amount,String concept,String reference) {
        var access=authorize(auth,organization,branch,true,false);
        if(!Set.of("INGRESO","EGRESO").contains(type==null?"":type) || !METHODS.contains(method==null?"":method)) throw new IllegalArgumentException("Selecciona un tipo y medio de pago válidos.");
        amount=money(amount,false);concept=text(concept,5,250,"concepto");reference=text(reference,0,120,"referencia");
        Result replay=begin(access,requestId,hash("MOVEMENT",access.scope().organizationId(),branch,id,revision,type,method,amount,concept,reference));if(replay!=null)return replay;
        var register=load(access,id,true);requireWritable(register,revision);
        if("INGRESO".equals(type))new OrderPaymentLedger(jdbc).assertNotRecordedReference(access.scope().organizationId(),branch,method,reference);
        else new OrderRefundLedger(jdbc).assertNotRecorded(access.scope().organizationId(),method,reference);
        BigDecimal next=expectedAfter(register,type,method,amount);
        UUID movement=UUID.randomUUID();
        jdbc.update("""
                INSERT INTO cash_movements(id,cash_register_id,branch_id,movement_type,source_module,amount_pen,payment_method,concept,reference_id,actor_email)
                VALUES (?,?,?,?,'CAJA_MANUAL',?,?,?,?,?)
                """,movement,id,branch,type,amount,method,concept,reference,auth.getName());
        jdbc.update("UPDATE cash_registers SET expected_closing_pen=?,revision=revision+1 WHERE id=?",next,id);
        audit.recordEvent(auth.getName(),"MANUAL_CASH_MOVEMENT","CashMovement",movement.toString(),"Declaración manual; no verifica un pago externo.");
        return finish(access,requestId,new Result(requestId,id,movement,"ABIERTA",revision+1));
    }
    public Result reverse(Authentication auth,UUID organization,UUID branch,UUID id,UUID movementId,UUID requestId,int revision,String reason) {
        var access=authorize(auth,organization,branch,true,true);reason=text(reason,5,250,"motivo");
        Result replay=begin(access,requestId,hash("REVERSE",access.scope().organizationId(),branch,id,movementId,revision,reason));if(replay!=null)return replay;
        var register=load(access,id,true);requireWritable(register,revision);
        var originals=jdbc.queryForList("SELECT * FROM cash_movements WHERE id=? AND cash_register_id=? FOR UPDATE",movementId,id);
        if(originals.isEmpty()) throw new ResourceNotFoundException("Movimiento no encontrado.");
        var original=originals.getFirst();
        if(!"CAJA_MANUAL".equals(original.get("source_module")) || original.get("reverses_id")!=null || original.get("payment_receipt_id")!=null || original.get("payment_refund_id")!=null
                || Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM cash_movements WHERE reverses_id=?)",Boolean.class,movementId)))
            throw new ConflictException("Solo se puede revertir una vez un movimiento manual. Una venta requiere su proceso de devolución.");
        String type="INGRESO".equals(original.get("movement_type"))?"EGRESO":"INGRESO",method=(String)original.get("payment_method");
        BigDecimal amount=(BigDecimal)original.get("amount_pen"),next=expectedAfter(register,type,method,amount);
        UUID reversal=UUID.randomUUID();
        jdbc.update("""
                INSERT INTO cash_movements(id,cash_register_id,branch_id,movement_type,source_module,amount_pen,payment_method,concept,actor_email,reverses_id)
                VALUES (?,?,?,?,'CAJA_REVERSO',?,?,?,?,?)
                """,reversal,id,branch,type,amount,method,reason,auth.getName(),movementId);
        jdbc.update("UPDATE cash_registers SET expected_closing_pen=?,revision=revision+1 WHERE id=?",next,id);
        audit.recordEvent(auth.getName(),"REVERSE_CASH_MOVEMENT","CashMovement",reversal.toString(),"Contraasiento de "+movementId);
        return finish(access,requestId,new Result(requestId,id,reversal,"ABIERTA",revision+1));
    }
    public Result close(Authentication auth,UUID organization,UUID branch,UUID id,UUID requestId,int revision,BigDecimal declared,String reason) {
        var access=authorize(auth,organization,branch,true,false);declared=money(declared,true);reason=text(reason,0,300,"motivo");
        Result replay=begin(access,requestId,hash("CLOSE",access.scope().organizationId(),branch,id,revision,declared,reason));if(replay!=null)return replay;
        var register=load(access,id,true);
        if(!"ABIERTA".equals(register.status()) || register.revision()!=revision) throw new ConflictException("La caja cambió o ya está cerrada. Actualiza antes del arqueo.");
        if(!"SANDBOX".equals(register.environment()) && !"LEGACY_UNCLASSIFIED".equals(register.environment())) throw new ConflictException("El entorno de caja no permite esta operación.");
        if((declared.compareTo(register.expectedCashPen())!=0 || !"SANDBOX".equals(register.environment())) && reason.length()<5)
            throw new IllegalArgumentException("Explica la diferencia de arqueo o la revisión del saldo histórico con al menos 5 caracteres.");
        if("SANDBOX".equals(register.environment())) {
            BigDecimal computed=jdbc.queryForObject("SELECT COALESCE(SUM(CASE WHEN movement_type='INGRESO' THEN amount_pen ELSE -amount_pen END),0) FROM cash_movements WHERE cash_register_id=? AND payment_method='EFECTIVO'",BigDecimal.class,id).add(register.openingPen());
            if(computed.compareTo(register.expectedCashPen())!=0) throw new ConflictException("El saldo requiere conciliación antes de cerrar; no se corrigió automáticamente.");
        }
        jdbc.update("UPDATE cash_registers SET status='CERRADA',closed_by=?,declared_closing_pen=?,variance_reason=?,closed_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC'),revision=revision+1 WHERE id=?",
                auth.getName(),declared,reason,id);
        audit.recordEvent(auth.getName(),"CLOSE_CASH_REGISTER","CashRegister",id.toString(),"Arqueo explícito; diferencia="+declared.subtract(register.expectedCashPen()));
        return finish(access,requestId,new Result(requestId,id,null,"CERRADA",revision+1));
    }
    public Result assignPos(Authentication auth,UUID organization,UUID branch,UUID id,UUID order,UUID requestId,int revision,String reason) {
        var access=authorize(auth,organization,branch,true,true);reason=text(reason,5,250,"motivo de asignación");
        if(auth.getAuthorities().stream().noneMatch(a->a.getAuthority().equals("orders.dispatch"))) throw new AccessDeniedException("No tienes permiso para gestionar pedidos.");
        Result replay=begin(access,requestId,hash("ASSIGN_POS",access.scope().organizationId(),branch,id,order,revision,reason));if(replay!=null)return replay;
        // Same order -> register lock order as payment approval; never post money or alter reserved stock here.
        var candidates=jdbc.queryForList("""
                SELECT p.cash_register_id,o.branch_id,o.payment_environment,o.payment_method,o.order_status,o.payment_status,
                    o.stock_released,o.financial_review_required,o.reservation_expires_at_utc
                FROM supplement_pos_commands p JOIN supplement_orders o ON o.id=p.order_id WHERE o.id=? FOR UPDATE OF o,p
                """,order);
        if(candidates.size()!=1)throw new ResourceNotFoundException("Pedido POS no encontrado.");
        var candidate=candidates.getFirst();
        if(!branch.equals(candidate.get("branch_id")) || !"SANDBOX".equals(candidate.get("payment_environment"))
                || !"EFECTIVO_MOSTRADOR".equals(candidate.get("payment_method")) || !"PENDIENTE_PAGO".equals(candidate.get("order_status"))
                || !"PENDIENTE".equals(candidate.get("payment_status")) || !Boolean.FALSE.equals(candidate.get("stock_released"))
                || !Boolean.FALSE.equals(candidate.get("financial_review_required"))
                || candidate.get("reservation_expires_at_utc")==null
                || !Boolean.TRUE.equals(jdbc.queryForObject("SELECT reservation_expires_at_utc>(CURRENT_TIMESTAMP AT TIME ZONE 'UTC') FROM supplement_orders WHERE id=?",Boolean.class,order)))
            throw new ConflictException("El pedido ya no es elegible para asignarlo. Revisa estado, sede y reserva de stock.");
        UUID previous=(UUID)candidate.get("cash_register_id");
        if(previous!=null && Boolean.TRUE.equals(jdbc.queryForObject("SELECT status='ABIERTA' FROM cash_registers WHERE id=?",Boolean.class,previous)))
            throw new ConflictException("Este pedido conserva una caja abierta. No se reasignó.");
        var register=load(access,id,true);requireWritable(register,revision);
        jdbc.update("UPDATE supplement_pos_commands SET cash_register_id=? WHERE order_id=?",id,order);
        jdbc.update("UPDATE cash_registers SET revision=revision+1 WHERE id=?",id);
        audit.recordEvent(auth.getName(),"ASSIGN_PENDING_POS_CASH","CashRegister",id.toString(),"Pedido="+order+"; motivo="+reason);
        return finish(access,requestId,new Result(requestId,id,null,"ABIERTA",revision+1));
    }
    private void requireWritable(Register register,int revision) {
        if(!"SANDBOX".equals(register.environment()) || !"ABIERTA".equals(register.status()) || register.revision()!=revision)
            throw new ConflictException("Actualiza y usa una caja de prueba abierta. Los saldos históricos no admiten nuevos movimientos.");
    }
    private BigDecimal expectedAfter(Register register,String type,String method,BigDecimal amount) {
        BigDecimal next=register.expectedCashPen();
        if("EFECTIVO".equals(method)) next="INGRESO".equals(type)?next.add(amount):next.subtract(amount);
        if(next.signum()<0 || next.compareTo(new BigDecimal("9999999999.99"))>0) throw new ConflictException("El movimiento dejaría un efectivo esperado fuera de rango.");
        return next;
    }
    private Result begin(Access access,UUID requestId,String hash) {
        if(requestId==null) throw new IllegalArgumentException("Actualiza el formulario para identificar esta operación de caja.");
        jdbc.update("INSERT INTO cash_operation_commands(actor_account_id,request_id,payload_hash) VALUES (?,?,?) ON CONFLICT DO NOTHING",access.actor().getId(),requestId,hash);
        Command command=jdbc.query("SELECT payload_hash,cash_register_id,movement_id,result_status,result_revision FROM cash_operation_commands WHERE actor_account_id=? AND request_id=? FOR UPDATE",
                (rs,n)->new Command(rs.getString(1),rs.getObject(2,UUID.class),rs.getObject(3,UUID.class),rs.getString(4),rs.getObject(5,Integer.class)),access.actor().getId(),requestId).getFirst();
        if(!hash.equals(command.hash())) throw new ConflictException("La referencia de operación ya tiene otros datos. Recupera el intento original.");
        if(command.registerId()==null)return null;
        load(access,command.registerId(),false); // Revalidate scope on replay.
        return new Result(requestId,command.registerId(),command.movementId(),command.status(),command.revision());
    }
    private Result finish(Access access,UUID requestId,Result result) {
        jdbc.update("UPDATE cash_operation_commands SET cash_register_id=?,movement_id=?,result_status=?,result_revision=? WHERE actor_account_id=? AND request_id=?",
                result.registerId(),result.movementId(),result.status(),result.revision(),access.actor().getId(),requestId);
        return result;
    }
    private static Register mapRegister(ResultSet rs,int row)throws SQLException {
        UUID id=rs.getObject("id",UUID.class);BigDecimal expected=rs.getBigDecimal("expected_closing_pen"),declared=rs.getBigDecimal("declared_closing_pen");
        return new Register(id,rs.getObject("branch_id",UUID.class),"CAJ-"+id.toString().substring(0,8).toUpperCase(Locale.ROOT),rs.getString("payment_environment"),rs.getString("status"),rs.getInt("revision"),
                rs.getBigDecimal("opening_amount_pen"),expected,declared,declared==null?null:declared.subtract(expected),rs.getString("variance_reason"),utc(rs,"opened_at_utc"),utc(rs,"closed_at_utc"));
    }
    private static String utc(ResultSet rs,String column)throws SQLException { var date=rs.getTimestamp(column);return date==null?null:date.toLocalDateTime().atOffset(java.time.ZoneOffset.UTC).toString(); }
    private static BigDecimal money(BigDecimal value,boolean zero) {
        if(value==null || value.scale()>2 || value.signum()<(zero?0:1) || value.compareTo(new BigDecimal("9999999999.99"))>0)
            throw new IllegalArgumentException("Indica un importe válido en soles, con hasta dos decimales y dentro del límite del formulario.");
        return value.setScale(2);
    }
    private static String text(String value,int min,int max,String field) {
        String result=value==null?"":value.trim();
        if(result.length()<min || result.length()>max || result.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("Revisa la longitud y caracteres de "+field+".");
        return result;
    }
    private static String hash(Object... fields) {
        try {
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            for(Object field:fields) { byte[] data=String.valueOf(field).getBytes(StandardCharsets.UTF_8);digest.update(ByteBuffer.allocate(4).putInt(data.length).array());digest.update(data); }
            return HexFormat.of().formatHex(digest.digest());
        }catch(java.security.NoSuchAlgorithmException impossible) {throw new IllegalStateException("No se pudo identificar el intento de caja.");}
    }
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public String export(Authentication auth,UUID organization,UUID branch,UUID id) {
        var access=authorize(auth,organization,branch,false,false);Register register=load(access,id,false);
        if(auth.getAuthorities().stream().noneMatch(a->a.getAuthority().equals("reports.export")))throw new AccessDeniedException("No tienes permiso de exportación.");
        var rows=movements(id,5001);
        if(rows.size()>5000)throw new ConflictException("Esta caja supera 5000 movimientos. Requiere una exportación acotada antes de continuar.");
        StringBuilder csv=new StringBuilder("Entorno,Caja,Fecha UTC,Tipo,Medio,Origen,Importe PEN,Concepto,Referencia,Revertido,Vinculo financiero\r\n");
        for(var row:rows)csv.append(String.join(",",List.of(csv(register.environment()),csv(register.code()),csv(row.createdAt()),csv(row.type()),csv(row.method()),csv(row.source()),row.amountPen().toPlainString(),csv(row.concept()),csv(row.reference()),csv(row.reversed()?"Sí":"No"),csv(row.refundLinked()?"Devolución":row.paymentLinked()?"Pago":"Sin vínculo")))).append("\r\n");
        return csv.toString();
    }
    private static String csv(String value) {
        String safe=value==null?"":value.replace('\r',' ').replace('\n',' ');
        if(safe.stripLeading().matches("^[=+@\\-].*"))safe="'"+safe;
        return "\""+safe.replace("\"","\"\"")+"\"";
    }
    private static String publicReference(String reference) {
        if(reference!=null && reference.matches("(?i)[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")) return "Referencia interna";
        return reference;
    }
}
