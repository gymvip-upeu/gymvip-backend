package com.gymvip.service;

import com.gymvip.service.MemberWorkspaceService;
import com.gymvip.service.CoverageService;
import com.gymvip.service.AuditService;
import com.gymvip.dto.AttendanceDtos.*;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.StringWriter;
import java.time.*;
import java.util.*;

@Service
@Transactional
public class AttendanceProcessingService {

    private final JdbcClient jdbc;
    private final CoverageService coverage;
    private final MemberWorkspaceService workspace;
    private final AuditService audit;
    private final Clock clock;

    public AttendanceProcessingService(
            JdbcClient jdbc,
            CoverageService coverage,
            MemberWorkspaceService workspace,
            AuditService audit,
            Clock clock
    ) {
        this.jdbc = jdbc;
        this.coverage = coverage;
        this.workspace = workspace;
        this.audit = audit;
        this.clock = clock;
    }

    public MemberCheckInResponse processMemberSelfCheckIn(
            String memberIdentifier,
            String challengeToken,
            UUID requestId,
            String ipAddress
    ) {
        Instant now = clock.instant();
        ZoneId limaZone = ZoneId.of("America/Lima");
        LocalDate today = LocalDate.now(clock.withZone(limaZone));

        // 1. Identificar al socio autenticado
        UUID clientId;
        try {
            clientId = workspace.ownClient(memberIdentifier);
        } catch (Exception e) {
            recordRejection(null, null, today, null, "UNAUTHORIZED_SESSION", "No se encontró ficha de socio activa asociada a la cuenta.", ipAddress, memberIdentifier);
            return MemberCheckInResponse.rejected("UNAUTHORIZED_SESSION", "No cuenta con acceso de socio activo en el sistema.", "Usuario", "");
        }

        var clientDataOpt = jdbc.sql("SELECT id, first_name, last_name, member_code, account_id, status FROM clients WHERE id = :id")
                .param("id", clientId)
                .query((rs, rowNum) -> Map.of(
                        "name", rs.getString("first_name") + " " + rs.getString("last_name"),
                        "code", rs.getString("member_code") != null ? rs.getString("member_code") : "",
                        "accountId", rs.getObject("account_id", UUID.class) != null ? rs.getObject("account_id", UUID.class) : UUID.randomUUID(),
                        "status", rs.getString("status") != null ? rs.getString("status") : "ACTIVO"
                ))
                .optional();

        if (clientDataOpt.isEmpty()) {
            recordRejection(clientId, null, today, null, "UNAUTHORIZED_SESSION", "No se encontró ficha de socio activa.", ipAddress, memberIdentifier);
            return MemberCheckInResponse.rejected("UNAUTHORIZED_SESSION", "No cuenta con acceso de socio activo en el sistema.", "Usuario", "");
        }
        var clientData = clientDataOpt.get();

        String memberName = (String) clientData.get("name");
        String memberCode = (String) clientData.get("code");
        UUID accountId = (UUID) clientData.get("accountId");
        String clientStatus = (String) clientData.get("status");

        if (!"ACTIVO".equalsIgnoreCase(clientStatus)) {
            recordRejection(clientId, accountId, today, null, "MEMBER_INACTIVE", "Ficha de socio inhabilitada o suspendida.", ipAddress, memberIdentifier);
            return MemberCheckInResponse.rejected("MEMBER_INACTIVE", "Su cuenta de socio se encuentra inactiva.", memberName, memberCode);
        }

        // 2. Validar Desafío QR
        String cleanToken = challengeToken != null ? challengeToken.trim() : "";
        var challengeRow = jdbc.sql("""
                SELECT c.id, c.terminal_id, c.expires_at_utc, t.name AS terminal_name, t.status AS terminal_status
                FROM attendance_terminal_challenges c
                JOIN attendance_terminals t ON t.id = c.terminal_id
                WHERE c.challenge_token = :token
                """)
                .param("token", cleanToken)
                .query((rs, rowNum) -> Map.of(
                        "terminalId", rs.getObject("terminal_id", UUID.class),
                        "terminalName", rs.getString("terminal_name"),
                        "terminalStatus", rs.getString("terminal_status"),
                        "expiresAt", rs.getTimestamp("expires_at_utc").toInstant()
                ))
                .optional();

        if (challengeRow.isEmpty()) {
            recordRejection(clientId, accountId, today, null, "CHALLENGE_INVALID", "Token QR de recepción no reconocido.", ipAddress, memberIdentifier);
            return MemberCheckInResponse.rejected("CHALLENGE_INVALID", "El código QR escaneado es inválido o no corresponde a una terminal autorizada.", memberName, memberCode);
        }

        UUID terminalId = (UUID) challengeRow.get().get("terminalId");
        String terminalName = (String) challengeRow.get().get("terminalName");
        String terminalStatus = (String) challengeRow.get().get("terminalStatus");
        Instant expiresAt = (Instant) challengeRow.get().get("expiresAt");

        // A valid QR is not an authorization to enter another company's branch.
        if (!terminalBelongsToMemberBranch(clientId, terminalId)) {
            // Attribute the rejection to the member, never to a foreign terminal's feed.
            recordRejection(clientId, accountId, today, null, "TERMINAL_SCOPE_DENIED",
                    "La terminal no corresponde a la sede autorizada del socio.", ipAddress, memberIdentifier);
            return MemberCheckInResponse.rejected("TERMINAL_SCOPE_DENIED",
                    "Este código QR no corresponde a tu sede autorizada. Consulta con recepción.", memberName, memberCode);
        }

        if (!"ACTIVA".equalsIgnoreCase(terminalStatus)) {
            recordRejection(clientId, accountId, today, terminalId, "TERMINAL_INACTIVE", "La terminal " + terminalName + " no está activa.", ipAddress, memberIdentifier);
            return MemberCheckInResponse.rejected("TERMINAL_INACTIVE", "La terminal de recepción se encuentra actualmente inactiva.", memberName, memberCode);
        }

        if (!now.isBefore(expiresAt)) {
            recordRejection(clientId, accountId, today, terminalId, "CHALLENGE_EXPIRED", "Token QR expirado a las " + expiresAt, ipAddress, memberIdentifier);
            return MemberCheckInResponse.rejected("CHALLENGE_EXPIRED", "El código QR ha expirado. Apunte nuevamente a la pantalla de recepción para leer el código renovado.", memberName, memberCode);
        }

        // 3. Validar vigencia de membresía (Coverage)
        coverage.lockAttendanceClient(clientId);
        String currentStatus=jdbc.sql("SELECT status FROM clients WHERE id=:client").param("client",clientId).query(String.class).single();
        if (!"ACTIVO".equals(currentStatus)) return MemberCheckInResponse.rejected("MEMBER_INACTIVE","Su cuenta de socio se encuentra inactiva.",memberName,memberCode);
        boolean alreadyRecorded=Boolean.TRUE.equals(jdbc.sql("SELECT EXISTS(SELECT 1 FROM member_attendance WHERE client_id=:client AND attendance_date=:day)")
                .param("client",clientId).param("day",today).query(Boolean.class).single());
        var verified = coverage.verify(clientId);
        if (alreadyRecorded && (verified.allowed() || coverage.recordedSessionStillValid(clientId,today))) {
            return MemberCheckInResponse.alreadyRegistered(today,now,memberName,memberCode);
        }
        if (!verified.allowed()) {
            String state = verified.state() != null ? verified.state() : "SIN_MEMBRESIA";
            String reasonCode = switch (state) {
                case "VENCIDO" -> "MEMBERSHIP_EXPIRED";
                case "CANCELADA" -> "MEMBERSHIP_CANCELLED";
                default -> "MEMBERSHIP_NOT_STARTED";
            };
            String userMsg = "Acceso no autorizado: " + verified.reason();
            recordRejection(clientId, accountId, today, terminalId, reasonCode, verified.reason(), ipAddress, memberIdentifier);
            return MemberCheckInResponse.rejected(reasonCode, userMsg, memberName, memberCode);
        }

        // 4. Registro atómico e idempotente de asistencia
        UUID attendanceId = UUID.randomUUID();
        String auditRef = "REF-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();

        int inserted = jdbc.sql("""
                INSERT INTO member_attendance (
                    id, client_id, attendance_date, checked_at_utc, recorded_by, terminal_id, check_in_method, request_id, audit_ref
                ) VALUES (
                    :id, :clientId, :day, :now, :actor, :terminalId, 'MEMBER_SCANNED_RECEPTION_QR', :reqId, :auditRef
                ) ON CONFLICT (client_id, attendance_date) DO NOTHING
                """)
                .param("id", attendanceId)
                .param("clientId", clientId)
                .param("day", today)
                .param("now", java.sql.Timestamp.from(now))
                .param("actor", memberIdentifier)
                .param("terminalId", terminalId)
                .param("reqId", requestId)
                .param("auditRef", auditRef)
                .update();

        if (inserted == 1) {
            coverage.consumeAttendance(clientId,attendanceId,today);
            audit.recordEvent(memberIdentifier, "MEMBER_SELF_CHECK_IN", "Client", clientId.toString(),
                    "Asistencia autoservicio en " + terminalName + " (" + today + ")");
            return MemberCheckInResponse.recorded(today, now, memberName, memberCode);
        } else {
            // Ya existe registro el día de hoy
            return MemberCheckInResponse.alreadyRegistered(today, now, memberName, memberCode);
        }
    }

    private boolean terminalBelongsToMemberBranch(UUID clientId, UUID terminalId) {
        return Boolean.TRUE.equals(jdbc.sql("""
                SELECT EXISTS (
                    SELECT 1 FROM clients c
                    LEFT JOIN accounts a ON a.id=c.account_id
                    JOIN branches member_branch
                      ON member_branch.id=COALESCE(c.branch_id,a.primary_branch_id,CAST(:legacyBranch AS uuid))
                    JOIN attendance_terminals t ON t.id=:terminal
                    JOIN branches terminal_branch
                      ON terminal_branch.id=COALESCE(t.venue_id,CAST(:legacyBranch AS uuid))
                    WHERE c.id=:client
                      AND member_branch.id=terminal_branch.id
                      AND member_branch.status='ACTIVO' AND terminal_branch.status='ACTIVO'
                      AND member_branch.organization_id=COALESCE(a.organization_id,CAST(:legacyOrganization AS uuid))
                ) AS terminal_in_scope
                """)
                .param("client", clientId).param("terminal", terminalId)
                .param("legacyBranch", com.gymvip.security.TenantScopeResolver.DEFAULT_BRANCH_ID)
                .param("legacyOrganization", com.gymvip.security.TenantScopeResolver.DEFAULT_ORG_ID)
                .query(Boolean.class).single());
    }

    private void recordRejection(
            UUID clientId,
            UUID accountId,
            LocalDate date,
            UUID terminalId,
            String reason,
            String details,
            String ip,
            String recordedBy
    ) {
        jdbc.sql("""
                INSERT INTO attendance_rejection_logs (
                    id, client_id, account_id, attempted_at_utc, attendance_date, terminal_id, rejection_reason, details, ip_address, recorded_by
                ) VALUES (
                    :id, :clientId, :accountId, :now, :date, :terminalId, :reason, :details, :ip, :recordedBy
                )
                """)
                .param("id", UUID.randomUUID())
                .param("clientId", clientId)
                .param("accountId", accountId)
                .param("now", java.sql.Timestamp.from(clock.instant()))
                .param("date", date)
                .param("terminalId", terminalId)
                .param("reason", reason)
                .param("details", details != null ? details.substring(0, Math.min(details.length(), 500)) : null)
                .param("ip", ip)
                .param("recordedBy", recordedBy)
                .update();
    }

    private static final String AGENDA_ROWS = """
        WITH events AS (
          SELECT a.id, a.client_id, a.attendance_date, a.checked_at_utc,
                 a.check_in_method, a.recorded_by, a.terminal_id,
                 'ATTENDANCE_RECORDED' AS status, 'Ingreso autorizado' AS details
          FROM member_attendance a
          UNION ALL
          SELECT r.id, r.client_id, r.attendance_date, r.attempted_at_utc,
                 'RECHAZO', r.recorded_by, r.terminal_id,
                 r.rejection_reason, COALESCE(r.details, '')
          FROM attendance_rejection_logs r
        ), scoped AS (
          SELECT e.*, c.first_name, c.last_name, c.member_code, doc.document_number,
                 COALESCE(t.name, 'Mostrador General') AS terminal_name
          FROM events e
          LEFT JOIN clients c ON c.id=e.client_id
          LEFT JOIN attendance_terminals t ON t.id=e.terminal_id
          LEFT JOIN accounts account ON account.id=c.account_id
          JOIN branches b ON b.id=COALESCE(t.venue_id,c.branch_id,account.primary_branch_id,CAST(:legacyBranch AS uuid))
          LEFT JOIN LATERAL (
              SELECT d.document_number FROM documents d WHERE d.client_id=c.id
              ORDER BY d.is_primary DESC,d.created_at DESC LIMIT 1
          ) doc ON TRUE
          WHERE b.organization_id=:organization
            AND (account.id IS NULL OR account.organization_id=:organization)
            AND (CAST(:branch AS uuid) IS NULL OR b.id=:branch)
            AND (CAST(:terminal AS uuid) IS NULL OR e.terminal_id=:terminal)
            AND (lower(COALESCE(c.first_name,'')) LIKE :q OR lower(COALESCE(c.last_name,'')) LIKE :q
                 OR lower(COALESCE(c.member_code,'')) LIKE :q OR COALESCE(doc.document_number,'') LIKE :q)
            AND (:method='TODOS' OR e.check_in_method=:method)
            AND (:status='TODOS' OR e.status=:status
                 OR (:status='APROBADO' AND e.status='ATTENDANCE_RECORDED')
                 OR (:status='RECHAZADO' AND e.status<>'ATTENDANCE_RECORDED'))
            -- Unattributed rejections are never assigned to the legacy gym by inference.
            AND (c.id IS NOT NULL OR t.id IS NOT NULL)
        )
        """;

    private JdbcClient.StatementSpec agendaQuery(String suffix,
            com.gymvip.security.TenantScopeResolver.OperationalScope selected,
            UUID terminal, String query, String method, String status) {
        return jdbc.sql(AGENDA_ROWS + suffix)
                .param("organization", selected.organizationId()).param("branch", selected.branchId())
                .param("legacyBranch", com.gymvip.security.TenantScopeResolver.DEFAULT_BRANCH_ID)
                .param("terminal", terminal)
                .param("q", query == null || query.isBlank() ? "%" : "%" + query.trim().toLowerCase(Locale.ROOT) + "%")
                .param("method", method == null ? "TODOS" : method)
                .param("status", status == null ? "TODOS" : status);
    }

    @Transactional(readOnly = true)
    public List<Map<String,Object>> getRecentFeed(int limit,
            com.gymvip.security.TenantScopeResolver.OperationalScope selected, UUID terminal) {
        return agendaQuery("SELECT * FROM scoped WHERE status='ATTENDANCE_RECORDED' ORDER BY checked_at_utc DESC,id LIMIT :lim",
                selected, terminal, null, null, null).param("lim", Math.clamp(limit,1,50))
                .query((rs,n) -> {
                    Map<String,Object> row = new HashMap<>();
                    row.put("id",rs.getObject("id",UUID.class));
                    row.put("clientId",rs.getObject("client_id",UUID.class));
                    row.put("memberName",rs.getString("first_name") + " " + rs.getString("last_name"));
                    row.put("memberCode",rs.getString("member_code"));
                    row.put("checkedAtUtc",rs.getTimestamp("checked_at_utc").toInstant().toString());
                    row.put("attendanceDate",rs.getDate("attendance_date").toLocalDate().toString());
                    row.put("checkInMethod",rs.getString("check_in_method"));
                    row.put("recordedBy",rs.getString("recorded_by"));
                    row.put("terminalName",rs.getString("terminal_name"));
                    row.put("status","APROBADO");
                    return row;
                }).list();
    }

    @Transactional(readOnly = true)
    public AgendaPageResponse queryAttendanceAgenda(LocalDate from, LocalDate to, String query,
            String method, String status, int page, int size,
            com.gymvip.security.TenantScopeResolver.OperationalScope selected) {
        int safePage=Math.max(0,page), safeSize=Math.clamp(size,1,100);
        LocalDate today=LocalDate.now(clock.withZone(ZoneId.of("America/Lima")));
        LocalDate start=from==null ? today.minusDays(7) : from, end=to==null ? today : to;
        if (end.isBefore(start)) throw new IllegalArgumentException("El fin no puede ser anterior al inicio.");
        var items=agendaQuery("SELECT * FROM scoped WHERE attendance_date BETWEEN :from AND :to ORDER BY checked_at_utc DESC,id LIMIT :lim OFFSET :off",
                selected,null,query,method,status).param("from",start).param("to",end)
                .param("lim",safeSize).param("off",(long)safePage*safeSize)
                .query((rs,n) -> new AgendaItemDto(rs.getObject("id",UUID.class),rs.getObject("client_id",UUID.class),
                    rs.getString("member_code"),rs.getString("first_name") == null ? "Desconocido" : rs.getString("first_name")+" "+rs.getString("last_name"),
                    maskDni(rs.getString("document_number")),rs.getDate("attendance_date").toLocalDate(),rs.getTimestamp("checked_at_utc").toInstant(),
                    rs.getString("check_in_method"),rs.getString("recorded_by"),rs.getObject("terminal_id",UUID.class),
                    rs.getString("terminal_name"),rs.getString("status"),rs.getString("details"))).list();
        long total=agendaQuery("SELECT count(*) FROM scoped WHERE attendance_date BETWEEN :from AND :to",selected,null,query,method,status)
                .param("from",start).param("to",end).query(Long.class).single();
        var stats=agendaQuery("""
                SELECT count(*) FILTER (WHERE attendance_date=:today AND status='ATTENDANCE_RECORDED') AS approved,
                       count(*) FILTER (WHERE attendance_date=:today AND status<>'ATTENDANCE_RECORDED') AS rejected,
                       count(*) FILTER (WHERE attendance_date BETWEEN :month AND :today AND status='ATTENDANCE_RECORDED') AS monthly
                FROM scoped
                """,selected,null,query,method,status).param("today",today).param("month",today.withDayOfMonth(1))
                .query((rs,n)->new AgendaStats(rs.getLong("approved"),rs.getLong("rejected"),rs.getLong("monthly"))).single();
        return new AgendaPageResponse(items,safePage,safeSize,total,(int)Math.ceil((double)total/safeSize),stats);
    }

    @Transactional(readOnly = true)
    public String exportAttendanceCsv(LocalDate from,LocalDate to,String query,String method,String status,
            com.gymvip.security.TenantScopeResolver.OperationalScope selected) {
        StringWriter writer=new StringWriter();
        writer.write("Fecha,Hora_Lima,Socio,Codigo_Socio,DNI_Enmascarado,Metodo,Terminal,Estado,Detalles\n");
        int page=0;
        AgendaPageResponse result;
        do {
            result=queryAttendanceAgenda(from,to,query,method,status,page++,100,selected);
            for (var item:result.content()) {
                String[] values={item.attendanceDate().toString(),item.checkedAtUtc().atZone(ZoneId.of("America/Lima")).toLocalTime().toString(),
                    item.memberName(),item.memberCode(),item.documentNumber(),item.checkInMethod(),item.terminalName(),item.status(),item.details()};
                writer.write(Arrays.stream(values).map(v->"\""+sanitizeCsv(v==null ? "" : v)+"\"").collect(java.util.stream.Collectors.joining(","))+"\n");
            }
        } while(page<result.totalPages());
        return writer.toString();
    }

    private static String maskDni(String doc) {
        if (doc == null || doc.length() < 4) return "****";
        return doc.substring(0, 2) + "****" + doc.substring(doc.length() - 2);
    }

    private static String sanitizeCsv(String val) {
        if (val == null) return "";
        String s = val.replace("\"", "\"\"");
        // Prevenir inyección de fórmulas de hojas de cálculo (=, +, -, @)
        if (s.startsWith("=") || s.startsWith("+") || s.startsWith("-") || s.startsWith("@")) {
            s = "'" + s;
        }
        return s;
    }
}
