package com.gymvip.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class OrderFinancialReportService {
    private static final ZoneId LIMA=ZoneId.of("America/Lima");
    private final JdbcTemplate jdbc;private final OrderFinanceScope scopes;private final Clock clock;
    public OrderFinancialReportService(JdbcTemplate jdbc,OrderFinanceScope scopes,Clock clock){this.jdbc=jdbc;this.scopes=scopes;this.clock=clock;}
    public record Row(String day,String source,String method,long payments,long refunds,BigDecimal grossPen,BigDecimal manualRefundPen,
            BigDecimal providerRefundPen,BigDecimal returnedPen,BigDecimal balancePen,long reviewedPayments,BigDecimal reviewedGrossPen) {}
    public record Totals(long payments,long refunds,BigDecimal grossPen,BigDecimal manualRefundPen,BigDecimal providerRefundPen,
            BigDecimal returnedPen,BigDecimal balancePen,long reviewedPayments,BigDecimal reviewedGrossPen) {}
    public record Report(String from,String until,String source,String method,String timeZone,String basis,String reviewStatusAt,String generatedAt,
            Totals totals,List<Row> rows,BigDecimal undatedRefundPen,long unregisteredOrders,long pendingOrders,boolean canExport) {}
    private record Filter(LocalDate from,LocalDate until,String source,String method,LocalDateTime start,LocalDateTime end) {}
    private Filter filter(LocalDate from,LocalDate until,String source,String method){
        LocalDate today=LocalDate.now(clock.withZone(LIMA));from=from==null?today.minusDays(7):from;until=until==null?today:until;
        source=source==null?"ALL":source;method=method==null?"ALL":method;
        if(from.getYear()<1900 || until.getYear()>2100 || until.isBefore(from) || ChronoUnit.DAYS.between(from,until)>92
                || !Set.of("ALL","APP","POS").contains(source) || !Set.of("ALL","EFECTIVO","YAPE","PLIN","TRANSFERENCIA","TARJETA").contains(method))
            throw new IllegalArgumentException("Selecciona fechas válidas (hasta93 días), origen y medio de pago.");
        return new Filter(from,until,source,method,LocalDateTime.ofInstant(from.atStartOfDay(LIMA).toInstant(),ZoneOffset.UTC),LocalDateTime.ofInstant(until.plusDays(1).atStartOfDay(LIMA).toInstant(),ZoneOffset.UTC));
    }
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Report report(Authentication auth,UUID organization,UUID branch,LocalDate from,LocalDate until,String source,String method){return build(auth,organization,branch,filter(from,until,source,method),false);}
    private Report build(Authentication auth,UUID organization,UUID branch,Filter filter,boolean export){
        var access=scopes.report(auth,organization,branch,export);UUID org=access.scope().organizationId();
        String matching=" AND (?='ALL' OR r.source=?) AND (?='ALL' OR r.method=?) ";
        String sql="""
                WITH events AS (
                  SELECT (r.recorded_at_utc AT TIME ZONE 'UTC' AT TIME ZONE 'America/Lima')::date AS day,r.source,r.method,
                    1::bigint AS payments,0::bigint AS refunds,r.amount_pen AS gross,0::numeric AS manual_refund,0::numeric AS provider_refund,
                    CASE WHEN o.financial_review_required OR (r.status='REVIEW' AND settled.id IS NULL) THEN 1 ELSE 0 END::bigint AS reviewed,
                    CASE WHEN o.financial_review_required OR (r.status='REVIEW' AND settled.id IS NULL) THEN r.amount_pen ELSE 0 END AS reviewed_gross
                  FROM order_payment_receipts r JOIN supplement_orders o ON o.id=r.order_id
                  LEFT JOIN order_return_settlements settled ON settled.receipt_id=r.id AND settled.receipt_revision_before=r.revision-1 AND settled.hold_released
                  WHERE r.organization_id=? AND r.branch_id=? AND r.environment='SANDBOX'
                    AND r.recorded_at_utc>=? AND r.recorded_at_utc<?
                """+matching+"""
                  UNION ALL
                  SELECT (f.recorded_at_utc AT TIME ZONE 'UTC' AT TIME ZONE 'America/Lima')::date,r.source,r.method,0,1,0,
                    CASE WHEN f.proof='MANUAL_CONFIRMED' THEN f.amount_pen ELSE 0 END,
                    CASE WHEN f.proof='PROVIDER_OBSERVED' THEN f.amount_pen ELSE 0 END,0,0
                  FROM order_payment_refunds f JOIN order_payment_receipts r ON r.id=f.receipt_id
                  WHERE f.organization_id=? AND f.branch_id=? AND r.environment='SANDBOX'
                    AND f.recorded_at_utc>=? AND f.recorded_at_utc<?
                """+matching+"""
                ) SELECT day,source,method,SUM(payments),SUM(refunds),SUM(gross),SUM(manual_refund),SUM(provider_refund),SUM(reviewed),SUM(reviewed_gross)
                  FROM events GROUP BY day,source,method ORDER BY day,source,method
                """;
        Object[] parameters={org,branch,filter.start(),filter.end(),filter.source(),filter.source(),filter.method(),filter.method(),
                org,branch,filter.start(),filter.end(),filter.source(),filter.source(),filter.method(),filter.method()};
        var rows=jdbc.query(sql,(r,n)->{
            BigDecimal gross=r.getBigDecimal(6),manual=r.getBigDecimal(7),provider=r.getBigDecimal(8),returned=manual.add(provider);
            return new Row(r.getDate(1).toLocalDate().toString(),r.getString(2),r.getString(3),r.getLong(4),r.getLong(5),gross,manual,provider,returned,gross.subtract(returned),r.getLong(9),r.getBigDecimal(10));
        },parameters);
        Totals totals=new Totals(rows.stream().mapToLong(Row::payments).sum(),rows.stream().mapToLong(Row::refunds).sum(),sum(rows,Row::grossPen),sum(rows,Row::manualRefundPen),
                sum(rows,Row::providerRefundPen),sum(rows,Row::returnedPen),sum(rows,Row::balancePen),rows.stream().mapToLong(Row::reviewedPayments).sum(),sum(rows,Row::reviewedGrossPen));
        // Snapshot of old observations without a dated ledger entry, never assigned to this period.
        BigDecimal undated=jdbc.queryForObject("""
                SELECT COALESCE(SUM(GREATEST(r.refunded_pen-COALESCE((SELECT SUM(f.amount_pen) FROM order_payment_refunds f WHERE f.receipt_id=r.id),0),0)),0)
                FROM order_payment_receipts r WHERE r.organization_id=? AND r.branch_id=?
                """+matching,BigDecimal.class,org,branch,filter.source(),filter.source(),filter.method(),filter.method());
        var excluded=jdbc.queryForList("""
                SELECT COUNT(*) FILTER(WHERE o.payment_status IN ('VERIFICADO','DEVUELTO') AND r.id IS NULL) AS unregistered,
                  COUNT(*) FILTER(WHERE o.order_status IN ('PENDIENTE_PAGO','PAGADO_POR_VERIFICAR') AND o.payment_status NOT IN ('VERIFICADO','DEVUELTO')) AS pending
                FROM supplement_orders o JOIN branches b ON b.id=o.branch_id LEFT JOIN order_payment_receipts r ON r.order_id=o.id
                LEFT JOIN supplement_pos_commands p ON p.order_id=o.id
                WHERE b.organization_id=? AND b.id=? AND o.created_at_utc>=? AND o.created_at_utc<?
                  AND (?='ALL' OR CASE WHEN p.order_id IS NULL THEN 'APP' ELSE 'POS' END=?)
                  AND (?='ALL' OR CASE o.payment_method WHEN 'EFECTIVO_MOSTRADOR' THEN 'EFECTIVO' WHEN 'TRANSFERENCIA_MANUAL' THEN 'TRANSFERENCIA'
                    WHEN 'TARJETA_PASARELA' THEN 'TARJETA' ELSE o.payment_method END=?)
                """,org,branch,filter.start(),filter.end(),filter.source(),filter.source(),filter.method(),filter.method()).getFirst();
        return new Report(filter.from().toString(),filter.until().toString(),filter.source(),filter.method(),"America/Lima","PAYMENT_AND_REFUND_REGISTRATION_DATE","CURRENT",
                clock.instant().toString(),totals,rows,undated,((Number)excluded.get("unregistered")).longValue(),((Number)excluded.get("pending")).longValue(),OrderFinanceScope.has(auth,"reports.export"));
    }
    private static BigDecimal sum(List<Row> rows,java.util.function.Function<Row,BigDecimal> value){return rows.stream().map(value).reduce(BigDecimal.ZERO,BigDecimal::add);}
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public String export(Authentication auth,UUID organization,UUID branch,LocalDate from,LocalDate until,String source,String method){
        Report report=build(auth,organization,branch,filter(from,until,source,method),true);
        StringBuilder csv=new StringBuilder("Desde,Hasta,Zona,Generado UTC,Fecha de registro,Origen,Medio,Cobros,Devoluciones,Cobrado PEN,Devolucion manual PEN,Devolucion proveedor PEN,Devolucion total PEN,Cobros menos devoluciones PEN,Cobros en revision actual,Importe en revision actual PEN\r\n");
        for(var row:report.rows())csv.append(String.join(",",List.of(csv(report.from()),csv(report.until()),csv(report.timeZone()),csv(report.generatedAt()),csv(row.day()),csv(row.source()),csv(row.method()),
                Long.toString(row.payments()),Long.toString(row.refunds()),row.grossPen().toPlainString(),row.manualRefundPen().toPlainString(),row.providerRefundPen().toPlainString(),
                row.returnedPen().toPlainString(),row.balancePen().toPlainString(),Long.toString(row.reviewedPayments()),row.reviewedGrossPen().toPlainString()))).append("\r\n");
        csv.append("\r\nNota,\"Registro SANDBOX; no es utilidad ni neto bancario. No suma movimientos de caja. Comisiones y CPE no incluidos.\"\r\n")
            .append("Devoluciones sin fecha de ledger (snapshot actual del ambito),").append(report.undatedRefundPen().toPlainString()).append("\r\n")
            .append("Pedidos verificados sin registro comun (fecha de pedido),").append(report.unregisteredOrders()).append("\r\n")
            .append("Pedidos pendientes excluidos (fecha de pedido),").append(report.pendingOrders()).append("\r\n");
        return csv.toString();
    }
    private static String csv(String value){String safe=value.replace('\r',' ').replace('\n',' ');if(safe.stripLeading().matches("^[=+@\\-].*"))safe="'"+safe;return "\""+safe.replace("\"","\"\"")+"\"";}
}
