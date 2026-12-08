package com.gymvip.service;

import com.gymvip.security.AccountPasswordPolicy;
import com.gymvip.service.CoverageService;
import com.gymvip.service.AuditService;
import com.gymvip.dto.RegisterClientRequest;
import com.gymvip.dto.ClientDetailResponse;
import com.gymvip.dto.ClientResponse;
import com.gymvip.exception.AccountEmailUnavailableException;
import com.gymvip.exception.AccountNotFoundException;
import com.gymvip.exception.ClientNotFoundException;
import com.gymvip.exception.ClientValidationException;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.DocumentDuplicateException;
import com.gymvip.exception.DuplicatePlanNameException;
import com.gymvip.exception.GlobalExceptionHandler;
import com.gymvip.exception.InsufficientSupplementStockException;
import com.gymvip.exception.InvalidCredentialsException;
import com.gymvip.exception.InvalidPlanException;
import com.gymvip.exception.LastAdminProtectionException;
import com.gymvip.exception.PlanNotFoundException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.exception.TooManyRequestsException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;

@Service
public class MemberWorkspaceService {
    public record Registration(@NotNull @Valid RegisterClientRequest client, @Size(max=2000) String notes, boolean createAccess) {}
    public record Credentials(String username, String temporaryPassword, boolean mustChangePassword,
                              String expiresAt, String invitationId, String emailDeliveryStatus) {
        public Credentials(String username, String temporaryPassword, boolean mustChangePassword) {
            this(username, temporaryPassword, mustChangePassword, null, null, "NOT_REQUESTED");
        }
    }
    public record Registered(ClientResponse client, Credentials credentials) {}
    public record StatusChange(@NotBlank @Pattern(regexp="ACTIVO|INACTIVO") String status, @NotNull Long version) {}
    public record Cancellation(@NotBlank @Size(max=500) String reason) {}
    public record PasswordChange(@NotBlank String currentPassword, @NotBlank @Size(min=12,max=72) String newPassword) {}
    public record ProfileUpdate(@NotBlank @Size(max=100) String firstName,
                                @NotBlank @Size(max=100) String lastName,
                                @Size(max=30) String phone) {}
    public record FavoriteRequest(@NotBlank String productId, @NotBlank String productTitle, @NotBlank String productCategory, @Size(max=250) String notes) {}
    public record FavoriteNoteUpdate(@Size(max=250) String notes) {}
    public record DynamicQrResponse(String token, String memberCode, String memberName, LocalDateTime expiresAtUtc, int ttlSeconds, String disclaimer) {}
    public record ConsentRequest(boolean termsAccepted, boolean privacyAcknowledged, boolean whatsappConsent, @Size(max=50) String documentVersion) {}
    public record ConsentStatus(boolean termsAccepted, boolean privacyAcknowledged, boolean whatsappConsent, String documentVersion, String acceptedAt) {}
    public record GymServiceItem(
        UUID id, String name, String description, String schedule, String location, boolean isIncluded,
        String status, String imageUrl, String includedPlanTypes, boolean isArchived
    ) {
        public GymServiceItem(UUID id, String name, String description, String schedule, String location, boolean isIncluded) {
            this(id, name, description, schedule, location, isIncluded, "DISPONIBLE", null, "TODOS", false);
        }
    }
    public record GymFaqItem(String id, String question, String answer, String category, int orderIndex) {}
    public record MemberInboxItem(String id, String accountId, String title, String message, String category,
                                  String createdAt, boolean isRead, boolean archived, boolean archivable) {
        public MemberInboxItem(String id, String accountId, String title, String message, String category, String createdAt, boolean isRead) {
            this(id, accountId, title, message, category, createdAt, isRead, false,
                    !Set.of("CRITICO", "CRÍTICO", "SEGURIDAD", "VENCIMIENTO").contains(category == null ? "" : category.toUpperCase(java.util.Locale.ROOT)));
        }

        MemberInboxItem archivedState(boolean value) {
            return new MemberInboxItem(id, accountId, title, message, category, createdAt, isRead, value, archivable);
        }
    }
    @jakarta.persistence.PersistenceContext private jakarta.persistence.EntityManager em;
    private final JdbcTemplate jdbc;
    private final ClientService clients;
    private final CoverageService coverage;
    private final AuditService audit;
    private final PasswordEncoder passwords;
    private final Clock clock;
    private final MemberAccessService access;

    @org.springframework.beans.factory.annotation.Autowired
    public MemberWorkspaceService(JdbcTemplate jdbc, ClientService clients, CoverageService coverage,
                                  AuditService audit, PasswordEncoder passwords, Clock clock,
                                  MemberAccessService access) {
        this.jdbc = jdbc;
        this.clients = clients;
        this.coverage = coverage;
        this.audit = audit;
        this.passwords = passwords;
        this.clock = clock;
        this.access = access;
    }

    public MemberWorkspaceService(JdbcTemplate jdbc, ClientService clients, CoverageService coverage,
                                  AuditService audit, PasswordEncoder passwords, Clock clock) {
        this(jdbc, clients, coverage, audit, passwords, clock, null);
    }
    private LocalDateTime now() { return LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC); }
    private void lockClient(UUID id) {
        if(jdbc.query("SELECT id FROM clients WHERE id=? FOR UPDATE",(r,n)->r.getObject(1,UUID.class),id).isEmpty())
            throw new ClientNotFoundException("Miembro no encontrado.");
    }
    @Transactional public Registered register(Registration request,String actor) {
        return register(request,actor,null);
    }
    @Transactional public Registered register(Registration request,String actor,UUID branchId) {
        var client=branchId==null?clients.registerClient(request.client(),actor):clients.registerClient(request.client(),actor,branchId);
        em.flush();
        jdbc.update("UPDATE clients SET notes=? WHERE id=?",request.notes(),client.id());
        return new Registered(client,request.createAccess()?provision(client.id(),actor):null);
    }
    @Transactional public Credentials provision(UUID id,String actor) {
        if (access != null) {
            return access.provision(id, actor);
        }
        lockClient(id);
        var row=jdbc.queryForMap("SELECT account_id,member_code,status FROM clients WHERE id=?",id);
        if(!"ACTIVO".equals(row.get("status"))) throw new ConflictException("Activa al miembro antes de habilitar su acceso.");
        if(row.get("account_id")!=null) throw new ConflictException("El miembro ya tiene acceso a la app. No se reemplazará su contraseña.");
        byte[] bytes=new byte[18];new SecureRandom().nextBytes(bytes);
        String secret=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)+"aA7!";
        String username=row.get("member_code").toString().toLowerCase(Locale.ROOT)+"@miembros.gymvip.local";
        UUID account=UUID.randomUUID();
        jdbc.update("INSERT INTO accounts(id,email,password_hash,status,must_change_password) VALUES (?,?,?,'ACTIVO',true)",account,username,passwords.encode(secret));
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,'CLIENTE')",account);
        jdbc.update("UPDATE clients SET account_id=?,version=version+1 WHERE id=?",account,id);
        audit.recordEvent(actor,"PROVISION_MEMBER_ACCESS","Client",id.toString(),"Acceso CLIENTE creado; cambio de contraseña obligatorio.");
        return new Credentials(username,secret,true);
    }
    @Transactional(readOnly=true) public Map<String,Object> workspace(UUID id) {
        var client=clients.getClientById(id);
        var result=new LinkedHashMap<String,Object>();result.put("client",client);
        result.put("notes",jdbc.queryForObject("SELECT notes FROM clients WHERE id=?",String.class,id));
        result.put("hasAppAccess",jdbc.queryForObject("SELECT account_id IS NOT NULL FROM clients WHERE id=?",Boolean.class,id));
        result.put("coverage",coverage.verify(id));
        result.put("periods",rows("""
            SELECT p.id,v.name AS plan_name,v.duration_days,p.start_date,p.end_date,
              v.price_pen,v.benefits,v.conditions,p.cancelled_at_utc,p.cancellation_reason,p.cancelled_by,
              EXISTS(SELECT 1 FROM payment_records r WHERE r.period_id=p.id AND r.amount_pen=v.price_pen AND r.currency='PEN') AS paid
            FROM memberships m JOIN membership_periods p ON p.membership_id=m.id JOIN plan_versions v ON v.id=p.plan_version_id
            WHERE m.client_id=? ORDER BY p.start_date DESC,p.created_at DESC,p.id
            """,id));
        result.put("payments",rows("""
            SELECT r.id,r.period_id,v.name AS plan_name,r.amount_pen,r.payment_method,r.external_reference,r.notes,r.payment_timestamp_utc
            FROM memberships m JOIN membership_periods p ON p.membership_id=m.id JOIN payment_records r ON r.period_id=p.id
            JOIN plan_versions v ON v.id=p.plan_version_id WHERE m.client_id=? ORDER BY r.payment_timestamp_utc DESC,r.id
            """,id));
        result.put("attendance",rows("SELECT id,attendance_date,checked_at_utc,recorded_by FROM member_attendance WHERE client_id=? ORDER BY attendance_date DESC LIMIT 100",id));
        result.put("attendanceCount",jdbc.queryForObject("SELECT count(*) FROM member_attendance WHERE client_id=?",Long.class,id));
        result.put("totalPaidPen",jdbc.queryForObject("SELECT coalesce(sum(amount_pen),0) FROM payment_records r JOIN memberships m ON m.id=r.membership_id WHERE m.client_id=?",java.math.BigDecimal.class,id));
        return result;
    }
    @Transactional(readOnly=true) public List<Map<String,Object>> attendanceHistory(UUID id) {
        clients.getClientById(id);
        return rows("SELECT id,attendance_date,checked_at_utc,recorded_by FROM member_attendance WHERE client_id=? ORDER BY attendance_date DESC, checked_at_utc DESC LIMIT 100",id);
    }
    private List<Map<String,Object>> rows(String sql,Object... args) {
        var rows=jdbc.queryForList(sql,args);
        rows.forEach(row -> row.replaceAll((key,value) -> value instanceof java.sql.Timestamp timestamp ? timestamp.toLocalDateTime().toString() : value instanceof java.sql.Date date ? date.toLocalDate().toString() : value));
        return rows;
    }
    @Transactional public ClientDetailResponse status(UUID id,StatusChange request,String actor) {
        // Activation also acquires the account before the client. Keep this order
        // even for direct service invocations, and reject a changed owner binding.
        var accounts=jdbc.query("SELECT a.id FROM accounts a JOIN clients c ON c.account_id=a.id WHERE c.id=? FOR UPDATE OF a",(r,n)->r.getObject(1,UUID.class),id);
        UUID account=accounts.isEmpty()?null:accounts.getFirst();
        if(jdbc.query("SELECT id FROM clients WHERE id=? AND account_id IS NOT DISTINCT FROM CAST(? AS uuid) FOR UPDATE",(r,n)->r.getObject(1,UUID.class),id,account).isEmpty())
            throw new ClientNotFoundException("Miembro no encontrado en su contexto actual.");
        if(jdbc.update("UPDATE clients SET status=?,version=version+1,updated_at=? WHERE id=? AND version=?",request.status(),now(),id,request.version())!=1)
            throw new ConflictException("La ficha cambió. Recárgala antes de cambiar el estado.");
        // Existing mobile sessions must stop working immediately when a member is deactivated.
        jdbc.update("UPDATE accounts SET status=? WHERE id=(SELECT account_id FROM clients WHERE id=?)",request.status(),id);
        if("INACTIVO".equals(request.status())) jdbc.update("DELETE FROM sessions WHERE account_id=(SELECT account_id FROM clients WHERE id=?)",id);
        audit.recordEvent(actor,"SET_MEMBER_STATUS","Client",id.toString(),request.status());
        return clients.getClientById(id);
    }
    @Transactional public Map<String,Object> checkIn(UUID id,String actor) {
        lockClient(id);
        if(!"ACTIVO".equals(jdbc.queryForObject("SELECT status FROM clients WHERE id=?",String.class,id))) throw new ConflictException("La ficha del socio está inactiva.");
        LocalDate day=LocalDate.now(clock.withZone(ZoneId.of("America/Lima")));
        boolean alreadyRecorded=Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM member_attendance WHERE client_id=? AND attendance_date=?)",Boolean.class,id,day));
        var verified=coverage.verify(id);
        if (alreadyRecorded && (verified.allowed() || coverage.recordedSessionStillValid(id,day))) {
            return Map.of("recorded",false,"attendanceDate",day,"message","La asistencia de hoy ya estaba registrada.");
        }
        if(!verified.allowed()) throw new ConflictException("No se puede registrar asistencia: "+verified.reason());
        UUID attendance=UUID.randomUUID();
        int inserted=jdbc.update("INSERT INTO member_attendance(id,client_id,attendance_date,checked_at_utc,recorded_by) VALUES (?,?,?,?,?) ON CONFLICT(client_id,attendance_date) DO NOTHING",attendance,id,day,now(),actor);
        if(inserted==1) {
            coverage.consumeAttendance(id,attendance,day);
            audit.recordEvent(actor,"MEMBER_CHECK_IN","Client",id.toString(),"Asistencia: "+day);
        }
        return Map.of("recorded",inserted==1,"attendanceDate",day,"message",inserted==1?"Asistencia registrada.":"La asistencia de hoy ya estaba registrada.");
    }
    @Transactional public void cancel(UUID id,UUID period,Cancellation request,String actor) {
        lockClient(id);
        var rows=jdbc.queryForList("SELECT p.id FROM membership_periods p JOIN memberships m ON m.id=p.membership_id WHERE p.id=? AND m.client_id=? FOR UPDATE OF m,p",period,id);
        if(rows.isEmpty()) throw new ResourceNotFoundException("Periodo no encontrado para este miembro.");
        if(jdbc.update("UPDATE membership_periods SET cancelled_at_utc=?,cancellation_reason=?,cancelled_by=? WHERE id=? AND cancelled_at_utc IS NULL",now(),request.reason().trim(),actor,period)==0)
            throw new ConflictException("El periodo ya está cancelado.");
        // Recalculate the contractual end from the remaining valid periods, preserving paid history.
        var ends=jdbc.queryForList("SELECT max(p.end_date) AS finish FROM membership_periods p JOIN memberships m ON m.id=p.membership_id WHERE m.client_id=? AND p.cancelled_at_utc IS NULL",id);
        Object end=ends.getFirst().get("finish");
        if(end==null) jdbc.update("UPDATE memberships SET status='CANCELADA' WHERE client_id=?",id);
        else jdbc.update("UPDATE memberships SET end_date=?,status='VIGENTE' WHERE client_id=?",end,id);
        audit.recordEvent(actor,"CANCEL_MEMBER_PERIOD","MembershipPeriod",period.toString(),request.reason().trim());
    }
    @Transactional(readOnly=true) public UUID ownClient(String email) {
        return findOwnClient(email)
            .orElseThrow(()->new org.springframework.security.access.AccessDeniedException("Acceso de miembro no habilitado."));
    }
    @Transactional(readOnly=true) public Optional<UUID> findOwnClient(String email) {
        return jdbc.query("""
            SELECT c.id FROM clients c JOIN accounts a ON a.id=c.account_id WHERE a.email=? AND c.status='ACTIVO'
              AND NOT EXISTS(SELECT 1 FROM account_roles ar WHERE ar.account_id=a.id AND ar.role_id IN ('SUPER_ADMIN','SOPORTE_PLATAFORMA'))
            """,(r,n)->r.getObject(1,UUID.class),email)
            .stream().findFirst();
    }

    @Transactional(readOnly = true)
    public UUID registeredBranch(UUID clientId) {
        return jdbc.query("SELECT branch_id FROM clients WHERE id=?", (rs, n) -> rs.getObject(1, UUID.class), clientId)
                .getFirst();
    }

    @Transactional
    public ClientDetailResponse updateOwnProfile(String actor, ProfileUpdate request) {
        UUID clientId = ownClient(actor);
        lockClient(clientId);
        jdbc.update("UPDATE clients SET first_name=?, last_name=?, phone_verified=CASE WHEN phone IS DISTINCT FROM ? THEN false ELSE phone_verified END, phone=?, version=version+1, updated_at=? WHERE id=?",
                request.firstName().trim(), request.lastName().trim(),
                request.phone() == null ? null : request.phone().trim(),
                request.phone() == null ? null : request.phone().trim(), now(), clientId);
        audit.recordEvent(actor, "UPDATE_OWN_PROFILE", "Client", clientId.toString(), "Datos de contacto actualizados.");
        return clients.getClientById(clientId);
    }
    @Transactional public void changePassword(String actor,PasswordChange request) {
        ownClient(actor);
        var account=jdbc.queryForMap("SELECT id,password_hash,temporary_password_expires_at FROM accounts WHERE email=? FOR UPDATE",actor);
        if(!passwords.matches(request.currentPassword(),account.get("password_hash").toString())) throw new IllegalArgumentException("La contraseña actual no es correcta.");
        var expiration=account.get("temporary_password_expires_at");
        if(expiration instanceof java.sql.Timestamp timestamp && !timestamp.toLocalDateTime().isAfter(now()))
            throw new InvalidCredentialsException("La contraseña temporal venció. Solicita una nueva invitación a Recepción.");
        AccountPasswordPolicy.validate(request.newPassword());
        if(passwords.matches(request.newPassword(),account.get("password_hash").toString()))
            throw new IllegalArgumentException("La nueva contraseña debe ser diferente de la contraseña actual.");
        UUID accountId = (UUID) account.get("id");
        jdbc.update("UPDATE accounts SET password_hash=? WHERE id=?",passwords.encode(request.newPassword()),accountId);
        if (access != null) {
            access.completeFirstPassword(accountId, actor);
        } else {
            jdbc.update("UPDATE accounts SET must_change_password=false,status='ACTIVO',temporary_password_expires_at=NULL WHERE id=?", accountId);
            jdbc.update("DELETE FROM sessions WHERE account_id=?", accountId);
            audit.recordEvent(actor,"CHANGE_MEMBER_PASSWORD","Account",accountId.toString(),"Contraseña actualizada y sesiones cerradas.");
        }
    }
    @Transactional public void createFirstPassword(String actor, String newPassword) {
        if (access == null) {
            throw new IllegalStateException("Servicio de activación no disponible.");
        }
        access.createFirstPassword(actor, newPassword);
    }
    @Transactional(readOnly=true) public boolean mustChange(String actor) { return Boolean.TRUE.equals(jdbc.queryForObject("SELECT must_change_password FROM accounts WHERE email=?",Boolean.class,actor)); }

    @Transactional(readOnly=true)
    public List<Map<String,Object>> listFavorites(UUID clientId) {
        return jdbc.query("""
            SELECT f.*, COALESCE(s.price_pen, 0) AS price_pen
            FROM member_favorites f LEFT JOIN supplements s ON s.id::text = f.product_id
            WHERE f.client_id = ? ORDER BY f.created_at_utc DESC
            """, (r,n) -> favoriteRow(r), clientId);
    }

    private Map<String,Object> favoriteRow(java.sql.ResultSet r) throws java.sql.SQLException {
        var result = new LinkedHashMap<String,Object>();
        result.put("id", r.getObject("id", UUID.class).toString());
        result.put("productId", r.getString("product_id"));
        result.put("productName", r.getString("product_title"));
        result.put("productCategory", r.getString("product_category"));
        result.put("personalNote", r.getString("notes"));
        result.put("pricePen", r.getBigDecimal("price_pen"));
        result.put("createdAt", r.getTimestamp("created_at_utc").toInstant().toString());
        result.put("updatedAt", r.getTimestamp("updated_at_utc").toInstant().toString());
        return result;
    }

    @Transactional(readOnly=true)
    public Map<String,Object> getFavorite(UUID clientId, UUID favoriteId) {
        return jdbc.query("""
            SELECT f.*, COALESCE(s.price_pen, 0) AS price_pen
            FROM member_favorites f LEFT JOIN supplements s ON s.id::text = f.product_id
            WHERE f.client_id = ? AND f.id = ?
            """, (r,n) -> favoriteRow(r), clientId, favoriteId).stream().findFirst()
            .orElseThrow(() -> new ResourceNotFoundException("Favorito no encontrado."));
    }

    @Transactional
    public Map<String,Object> addFavorite(UUID clientId, FavoriteRequest request) {
        lockClient(clientId);
        var existing = jdbc.queryForList("SELECT id FROM member_favorites WHERE client_id=? AND product_id=?", clientId, request.productId());
        if (!existing.isEmpty()) {
            return getFavorite(clientId, (UUID) existing.getFirst().get("id"));
        }
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO member_favorites(id, client_id, product_id, product_title, product_category, notes, created_at_utc, updated_at_utc) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", id, clientId, request.productId(), request.productTitle(), request.productCategory(), request.notes(), now(), now());
        return getFavorite(clientId, id);
    }

    @Transactional
    public Map<String,Object> updateFavoriteNote(UUID clientId, UUID favoriteId, String notes) {
        lockClient(clientId);
        int updated = jdbc.update("UPDATE member_favorites SET notes = ?, updated_at_utc = ? WHERE id = ? AND client_id = ?", notes, now(), favoriteId, clientId);
        if (updated == 0) {
            throw new ResourceNotFoundException("Favorito no encontrado.");
        }
        return getFavorite(clientId, favoriteId);
    }

    @Transactional
    public Map<String,Object> removeFavorite(UUID clientId, UUID favoriteId) {
        lockClient(clientId);
        int deleted = jdbc.update("DELETE FROM member_favorites WHERE id = ? AND client_id = ?", favoriteId, clientId);
        if (deleted == 0) {
            throw new ResourceNotFoundException("Favorito no encontrado.");
        }
        return Map.of("id", favoriteId, "deleted", true);
    }

    @Transactional
    public DynamicQrResponse generateDynamicQr(UUID clientId) {
        lockClient(clientId);
        var row = jdbc.queryForMap("SELECT member_code, first_name, last_name, status FROM clients WHERE id=?", clientId);
        if (!"ACTIVO".equals(row.get("status"))) {
            throw new ConflictException("Cuenta de miembro inhabilitada.");
        }
        String memberCode = row.get("member_code").toString();
        String memberName = row.get("first_name") + " " + row.get("last_name");
        String secretNonce = UUID.randomUUID().toString().replace("-", "");
        LocalDateTime expires = now().plusSeconds(60);
        String token = "gymvip://access/v1?cid=" + clientId + "&code=" + memberCode + "&nonce=" + secretNonce + "&exp=" + expires.toEpochSecond(ZoneOffset.UTC);
        jdbc.update("INSERT INTO member_dynamic_qr_tokens(id, client_id, token, expires_at_utc, created_at_utc) VALUES (?, ?, ?, ?, ?)", UUID.randomUUID(), clientId, token, expires, now());
        return new DynamicQrResponse(token, memberCode, memberName, expires, 60, "No es autorización de ingreso. Presente este código en mostrador para verificación.");
    }

    @Transactional(readOnly = true)
    public List<GymFaqItem> listFaqs() {
        try {
            var rows = jdbc.query("""
                SELECT id, question, answer, category, display_order
                FROM gym_faqs WHERE is_active=true ORDER BY display_order, id
                """, (row, index) -> new GymFaqItem(
                    row.getString("id"), row.getString("question"), row.getString("answer"),
                    row.getString("category"), row.getInt("display_order")));
            if (!rows.isEmpty()) return rows;
        } catch (Exception ignored) {}
        return List.of(
            new GymFaqItem("faq-01", "¿Cómo consulto la vigencia de mi plan?", "En la sección de perfil de la app móvil o mostrador de recepción.", "Membresías", 1),
            new GymFaqItem("faq-02", "¿Cómo ingreso al gimnasio?", "Presenta tu código QR dinámico de acceso en la recepción.", "Acceso", 2),
            new GymFaqItem("faq-03", "¿Puedo congelar mi membresía?", "El congelamiento aplica según las condiciones de tu plan adquirido.", "Políticas", 3)
        );
    }

    @Transactional(readOnly = true)
    public List<GymServiceItem> listServices() {
        try {
            var rows = jdbc.query("""
                SELECT id, name, description, schedule, location, is_included,
                       COALESCE(status, 'DISPONIBLE') AS status, image_url,
                       COALESCE(included_plan_types, 'TODOS') AS included_plan_types,
                       COALESCE(is_archived, false) AS is_archived
                FROM gym_services
                WHERE is_archived = false
                ORDER BY display_order ASC, name ASC
            """, (r, n) -> new GymServiceItem(
                    r.getObject("id", UUID.class),
                    r.getString("name"),
                    r.getString("description"),
                    r.getString("schedule"),
                    r.getString("location"),
                    r.getBoolean("is_included"),
                    r.getString("status"),
                    r.getString("image_url"),
                    r.getString("included_plan_types"),
                    r.getBoolean("is_archived")
            ));
            if (!rows.isEmpty()) return rows;
        } catch (Exception ignored) {}
        return List.of(
            new GymServiceItem(UUID.fromString("c0000001-0000-0000-0000-000000000001"), "Musculación y Peso Libre", "Equipamiento de alta gama con barras olímpicas, mancuernas hasta 50kg y máquinas de placas selectorizadas.", "Lunes a Domingo (horario regular)", "Piso 1 - Sala Principal", true),
            new GymServiceItem(UUID.fromString("c0000001-0000-0000-0000-000000000002"), "Zona Cardiovascular", "Cintas de correr de última generación, elípticas, bicicletas de spinning y remos con monitoreo de ritmo cardíaco.", "Lunes a Domingo (horario regular)", "Piso 2 - Sala Cardio", true),
            new GymServiceItem(UUID.fromString("c0000001-0000-0000-0000-000000000003"), "Clases Grupales VIP", "Sesiones guiadas de funcional, spinning, yoga y pilates incluidas según cupo y disponibilidad diaria.", "L-V 7:00 - 9:00 y 18:00 - 21:00", "Piso 2 - Sala Multiusos", true),
            new GymServiceItem(UUID.fromString("c0000001-0000-0000-0000-000000000004"), "Lockers y Vestuarios", "Casilleros de uso diario con llave personal, duchas con agua caliente y área de cambiadores climatizada.", "Lunes a Domingo (horario regular)", "Planta Baja - Vestuarios", true),
            new GymServiceItem(UUID.fromString("c0000001-0000-0000-0000-000000000005"), "Asesoría Nutricional Básica", "Orientación y recomendaciones de suplementación deportiva aprobada por especialistas autorizados.", "Martes y Jueves 16:00 - 20:00", "Consultorio VIP", true),
            new GymServiceItem(UUID.fromString("c0000001-0000-0000-0000-000000000006"), "Sauna Seco", "Zona de recuperación térmica e higiene postural para miembros con plan activo.", "Viernes a Domingo 14:00 - 20:00", "Área de Bienestar", true)
        );
    }

    @Transactional(readOnly = true)
    public ConsentStatus getConsents(UUID clientId) {
        clients.getClientById(clientId);
        try {
            var rows = jdbc.query("SELECT terms_accepted, privacy_acknowledged, whatsapp_consent, document_version, accepted_at_utc FROM member_consents WHERE client_id=?",
                    (r, n) -> new ConsentStatus(r.getBoolean("terms_accepted"), r.getBoolean("privacy_acknowledged"), r.getBoolean("whatsapp_consent"), r.getString("document_version"), String.valueOf(r.getObject("accepted_at_utc"))),
                    clientId);
            if (!rows.isEmpty()) return rows.get(0);
        } catch (Exception ignored) {}
        Boolean wsConsent = false;
        try {
            wsConsent = jdbc.queryForObject("SELECT consent_whatsapp FROM clients WHERE id=?", Boolean.class, clientId);
        } catch (Exception ignored) {}
        return new ConsentStatus(false, false, Boolean.TRUE.equals(wsConsent), "v1.0", null);
    }

    @Transactional
    public ConsentStatus saveConsents(UUID clientId, ConsentRequest request) {
        lockClient(clientId);
        String version = (request.documentVersion() != null && !request.documentVersion().isBlank()) ? request.documentVersion() : "v1.0";
        try {
            jdbc.update("""
                INSERT INTO member_consents(id, client_id, terms_accepted, privacy_acknowledged, whatsapp_consent, document_version, accepted_at_utc, updated_at_utc)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (client_id) DO UPDATE SET
                    terms_accepted = EXCLUDED.terms_accepted,
                    privacy_acknowledged = EXCLUDED.privacy_acknowledged,
                    whatsapp_consent = EXCLUDED.whatsapp_consent,
                    document_version = EXCLUDED.document_version,
                    updated_at_utc = EXCLUDED.updated_at_utc
            """, UUID.randomUUID(), clientId, request.termsAccepted(), request.privacyAcknowledged(), request.whatsappConsent(), version, now(), now());
        } catch (Exception ignored) {}
        try {
            jdbc.update("UPDATE clients SET consent_whatsapp=? WHERE id=?", request.whatsappConsent(), clientId);
        } catch (Exception ignored) {}
        return new ConsentStatus(request.termsAccepted(), request.privacyAcknowledged(), request.whatsappConsent(), version, now().toString());
    }

    @Transactional(readOnly = true)
    public List<MemberInboxItem> inboxForAccount(String email, boolean archived) {
        UUID accountId = jdbc.queryForObject("SELECT id FROM accounts WHERE email=?", UUID.class, email);
        Set<String> dismissed = new HashSet<>(jdbc.query("SELECT item_id FROM inbox_archives WHERE account_id=?",
                (rs, n) -> rs.getString(1), accountId));
        return accountNotices(email).stream()
                .map(item -> item.archivedState(dismissed.contains(item.id()) || automaticallyArchived(item)))
                .filter(item -> item.archived() == archived)
                .sorted(java.util.Comparator.comparing(MemberInboxItem::createdAt).reversed())
                .limit(100).toList();
    }

    /** Counts in PostgreSQL across all real sources, independently from the bounded preview. */
    @Transactional(readOnly = true)
    public long unreadInboxCount(String email) {
        Long count = jdbc.queryForObject("""
            WITH actor AS (
                SELECT a.id, COALESCE(a.organization_id, ?::uuid) AS organization_id,
                    (SELECT c.id FROM clients c WHERE c.account_id=a.id AND c.status='ACTIVO'
                        AND NOT EXISTS(SELECT 1 FROM account_roles ar WHERE ar.account_id=a.id AND ar.role_id IN ('SUPER_ADMIN','SOPORTE_PLATAFORMA')) LIMIT 1) AS client_id
                FROM accounts a WHERE a.email=?
            ), notices AS (
                SELECT n.id::text AS item_id, COALESCE(n.category,'COMUNICADO') AS category,
                    COALESCE(n.created_at_utc,CURRENT_TIMESTAMP) AS created_at,
                    CASE WHEN a.client_id IS NOT NULL THEN EXISTS(
                        SELECT 1 FROM member_inbox_reads r WHERE r.client_id=a.client_id AND r.item_id=n.id::text)
                    ELSE EXISTS(SELECT 1 FROM staff_inbox_reads r WHERE r.account_id=a.id AND r.item_id=n.id::text) END AS is_read
                FROM gym_announcements n CROSS JOIN actor a
                WHERE n.is_active AND %s
                UNION ALL
                SELECT n.id::text, CASE WHEN n.rule_type LIKE 'POST_EXPIRY_%%' THEN 'VENCIMIENTO' ELSE 'RECORDATORIO' END,
                    n.created_at, EXISTS(SELECT 1 FROM member_inbox_reads r WHERE r.client_id=a.client_id AND r.item_id=n.id::text)
                FROM sent_reminder_dispatches n CROSS JOIN actor a
                WHERE n.client_id=a.client_id AND n.channel='APP' AND n.status='DISPONIBLE'
                UNION ALL
                SELECT e.id::text, CASE WHEN e.event_type='REPROGRAMADA' THEN 'HORARIO' ELSE 'RESERVA' END, e.created_at,
                    EXISTS(SELECT 1 FROM member_inbox_reads mr WHERE mr.client_id=a.client_id AND mr.item_id=e.id::text)
                FROM class_reservation_events e JOIN class_reservations r ON r.id=e.reservation_id CROSS JOIN actor a
                WHERE r.client_id=a.client_id
                UNION ALL
                SELECT n.id::text, 'CONDICIONES_COMERCIALES', n.created_at,
                    EXISTS(SELECT 1 FROM staff_inbox_reads r WHERE r.account_id=a.id AND r.item_id=n.id::text)
                FROM commercial_change_notices n CROSS JOIN actor a WHERE n.account_id=a.id
                UNION ALL
                SELECT n.id::text,'TRASLADO_MEMBRESIA',n.created_at,
                    CASE WHEN a.client_id IS NOT NULL THEN EXISTS(SELECT 1 FROM member_inbox_reads r WHERE r.client_id=a.client_id AND r.item_id=n.id::text)
                    ELSE EXISTS(SELECT 1 FROM staff_inbox_reads r WHERE r.account_id=a.id AND r.item_id=n.id::text) END
                FROM membership_transfer_notices n CROSS JOIN actor a WHERE n.account_id=a.id
            )
            SELECT COUNT(DISTINCT n.item_id) FROM notices n CROSS JOIN actor a
            WHERE NOT n.is_read AND NOT EXISTS(SELECT 1 FROM inbox_archives x WHERE x.account_id=a.id AND x.item_id=n.item_id)
                AND (UPPER(n.category) IN ('CRITICO','CRÍTICO','SEGURIDAD','VENCIMIENTO') OR n.created_at>?)
            """.formatted(announcementRecipientSql("a.id")), Long.class, TenantScopeResolver.DEFAULT_ORG_ID, email, java.sql.Timestamp.from(clock.instant().minus(Duration.ofDays(30))));
        return count == null ? 0 : count;
    }

    @Transactional
    public void archiveInboxItem(String email, String itemId) {
        UUID accountId = jdbc.queryForObject("SELECT id FROM accounts WHERE email=?", UUID.class, email);
        MemberInboxItem item = accountNotices(email).stream().filter(notice -> notice.id().equals(itemId)).findFirst()
                .orElseGet(() -> ownClassScheduleNotice(email,itemId));
        if (!item.isRead() || !item.archivable()) {
            throw new com.gymvip.exception.ConflictException("Este aviso debe estar leído y ser archivable.");
        }
        jdbc.update("INSERT INTO inbox_archives(account_id,item_id) VALUES (?,?) ON CONFLICT DO NOTHING", accountId, itemId);
    }

    private List<MemberInboxItem> accountNotices(String email) {
        var items = new java.util.ArrayList<>(findOwnClient(email).map(this::listInbox).orElseGet(() -> listGeneralAnnouncements(email)));
        items.addAll(jdbc.query("""
            SELECT n.id,n.account_id,n.title,n.message,n.created_at,
                   EXISTS(SELECT 1 FROM staff_inbox_reads r WHERE r.account_id=n.account_id AND r.item_id=n.id::text) AS is_read
            FROM commercial_change_notices n JOIN accounts a ON a.id=n.account_id
            WHERE LOWER(a.email)=LOWER(?) ORDER BY n.created_at DESC LIMIT 50
            """, (r,n) -> new MemberInboxItem(r.getString("id"),r.getString("account_id"),r.getString("title"),
            r.getString("message"),"CONDICIONES_COMERCIALES",r.getTimestamp("created_at").toInstant().toString(),r.getBoolean("is_read")),email));
        items.addAll(jdbc.query("""
            SELECT n.*,CASE WHEN c.id IS NOT NULL THEN EXISTS(SELECT 1 FROM member_inbox_reads r WHERE r.client_id=c.id AND r.item_id=n.id::text)
              ELSE EXISTS(SELECT 1 FROM staff_inbox_reads r WHERE r.account_id=a.id AND r.item_id=n.id::text) END AS is_read
            FROM membership_transfer_notices n JOIN accounts a ON a.id=n.account_id
            LEFT JOIN clients c ON c.account_id=a.id AND c.status='ACTIVO'
            WHERE LOWER(a.email)=LOWER(?) ORDER BY n.created_at DESC LIMIT 100
            """,(r,n)->new MemberInboxItem(r.getString("id"),r.getString("account_id"),r.getString("title"),r.getString("message"),
                "TRASLADO_MEMBRESIA",r.getTimestamp("created_at").toInstant().toString(),r.getBoolean("is_read")),email));
        return items;
    }

    /** Exact own reprogramming event, independent of the bounded inbox preview. */
    @Transactional(readOnly=true)
    public MemberInboxItem ownClassScheduleNotice(String email,String itemId){
        UUID event;
        try{if(itemId==null||!itemId.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))throw new IllegalArgumentException();event=UUID.fromString(itemId);}
        catch(IllegalArgumentException invalid){throw new ResourceNotFoundException("Aviso no encontrado.");}
        UUID client=findOwnClient(email).orElseThrow(()->new ResourceNotFoundException("Aviso no encontrado."));
        var rows=jdbc.query("""
            SELECT e.id,c.account_id,e.title,e.message,e.created_at,
                EXISTS(SELECT 1 FROM member_inbox_reads m WHERE m.client_id=c.id AND m.item_id=e.id::text) AS is_read,
                EXISTS(SELECT 1 FROM inbox_archives x WHERE x.account_id=c.account_id AND x.item_id=e.id::text) AS archived
            FROM class_reservation_events e JOIN class_reservations r ON r.id=e.reservation_id
            JOIN clients c ON c.id=r.client_id WHERE r.client_id=? AND e.id=? AND e.event_type='REPROGRAMADA'
            """,(r,n)->{
                var item=new MemberInboxItem(r.getString("id"),r.getString("account_id"),r.getString("title"),r.getString("message"),"HORARIO",r.getTimestamp("created_at").toInstant().toString(),r.getBoolean("is_read"));
                return item.archivedState(r.getBoolean("archived")||automaticallyArchived(item));
            },client,event);
        return rows.stream().findFirst().orElseThrow(()->new ResourceNotFoundException("Aviso no encontrado."));
    }

    private boolean automaticallyArchived(MemberInboxItem item) {
        if (!item.archivable() || item.createdAt() == null) return false;
        try {
            return !Instant.parse(item.createdAt()).isAfter(clock.instant().minus(java.time.Duration.ofDays(30)));
        } catch (java.time.format.DateTimeParseException ex) {
            return false;
        }
    }

    /** Recipient authorization for every gym-announcement query, including mutations and badge counts.
     * Platform support has its own feed; category names never turn gym operations into platform notices.
     * Only fixed SQL expressions supplied by this class may be passed here.
     */
    private static String announcementRecipientSql(String accountExpression) {
        return """
            EXISTS(SELECT 1 FROM accounts recipient
                WHERE recipient.id=%s
                  AND NOT EXISTS(SELECT 1 FROM account_roles roles WHERE roles.account_id=recipient.id
                      AND roles.role_id IN ('SUPER_ADMIN','SOPORTE_PLATAFORMA'))
                  AND n.organization_id=COALESCE(recipient.organization_id,'%s'::uuid)
                  AND (
                      (EXISTS(SELECT 1 FROM clients member WHERE member.account_id=recipient.id AND member.status='ACTIVO')
                          AND n.target_audience IN ('TODOS','SOCIOS','CLIENTES','CLIENTE'))
                      OR (NOT EXISTS(SELECT 1 FROM clients member WHERE member.account_id=recipient.id AND member.status='ACTIVO')
                          AND (n.target_audience='TODOS' OR (n.target_audience='STAFF'
                              AND EXISTS(SELECT 1 FROM account_roles roles WHERE roles.account_id=recipient.id
                                  AND roles.role_id IN ('ADMIN','ADMIN_EMPRESA','GERENTE','GERENTE_GENERAL','GERENTE_SEDE',
                                      'AUDITOR','AUDITOR_EMPRESA','CONTADOR','RECURSOS_HUMANOS','RECEPCION','ENTRENADOR',
                                      'CAJERO','INVENTARIO','COMPRAS','ENTRENADOR_JEFE','MARKETING','ATENCION_CLIENTE','MANTENIMIENTO')))))
                  )
                  AND (
                      COALESCE(n.draft_branch_id,(SELECT facility.branch_id FROM gym_services facility WHERE facility.id=n.facility_id)) IS NULL
                      OR (NOT EXISTS(SELECT 1 FROM clients member WHERE member.account_id=recipient.id AND member.status='ACTIVO')
                          AND EXISTS(SELECT 1 FROM account_roles roles WHERE roles.account_id=recipient.id
                              AND roles.role_id IN ('ADMIN','ADMIN_EMPRESA','GERENTE','GERENTE_GENERAL','AUDITOR','AUDITOR_EMPRESA','CONTADOR','RECURSOS_HUMANOS')))
                      OR COALESCE(n.draft_branch_id,(SELECT facility.branch_id FROM gym_services facility WHERE facility.id=n.facility_id))=
                          COALESCE((SELECT member.branch_id FROM clients member WHERE member.account_id=recipient.id AND member.status='ACTIVO' LIMIT 1),
                              recipient.primary_branch_id, CASE WHEN COALESCE(recipient.organization_id,'%s'::uuid)='%s'::uuid THEN '%s'::uuid END)
                  ))
            """.formatted(accountExpression,TenantScopeResolver.DEFAULT_ORG_ID,TenantScopeResolver.DEFAULT_ORG_ID,
                TenantScopeResolver.DEFAULT_ORG_ID,TenantScopeResolver.DEFAULT_BRANCH_ID);
    }

    @Transactional(readOnly = true)
    public List<MemberInboxItem> listGeneralAnnouncements(String email) {
        UUID accountId = jdbc.queryForObject("SELECT id FROM accounts WHERE email=?", UUID.class, email);
        Set<String> readIds = new HashSet<>(jdbc.query(
                "SELECT item_id FROM staff_inbox_reads WHERE account_id=?", (r, n) -> r.getString(1), accountId));
        try {
            var items = jdbc.query("""
                SELECT n.id::text, n.title, n.message, n.category, n.created_at_utc
                FROM gym_announcements n
                WHERE n.is_active = true AND %s
                ORDER BY created_at_utc DESC LIMIT 50
            """.formatted(announcementRecipientSql("?")), (r, n) -> new MemberInboxItem(
                    r.getString("id"),
                    accountId.toString(),
                    r.getString("title"),
                    r.getString("message"),
                    r.getString("category") != null ? r.getString("category") : "COMUNICADO",
                    r.getTimestamp("created_at_utc") != null ? r.getTimestamp("created_at_utc").toInstant().toString() : now().toString(),
                    readIds.contains(r.getString("id"))
            ), accountId);
            if (!items.isEmpty()) return items;
        } catch (Exception ignored) {}
        return List.of();
    }

    @Transactional
    public Map<String, Object> markGeneralAnnouncementRead(String email, String itemId) {
        UUID accountId = jdbc.queryForObject("SELECT id FROM accounts WHERE email=?", UUID.class, email);
        Boolean exists = jdbc.queryForObject(
                """
                SELECT EXISTS(SELECT 1 FROM gym_announcements n WHERE n.id::text=? AND n.is_active=true AND %s)
                """.formatted(announcementRecipientSql("?")), Boolean.class, itemId, accountId);
        if (!Boolean.TRUE.equals(exists)) {
            boolean commercial = Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM commercial_change_notices WHERE id::text=? AND account_id=?)",
                    Boolean.class,itemId,accountId));
            boolean transfer=Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM membership_transfer_notices WHERE id::text=? AND account_id=?)",Boolean.class,itemId,accountId));
            if (!commercial && !transfer) throw new ResourceNotFoundException("Aviso no encontrado.");
        }
        jdbc.update("""
            INSERT INTO staff_inbox_reads(id, account_id, item_id, read_at_utc) VALUES (?, ?, ?, ?)
            ON CONFLICT(account_id, item_id) DO NOTHING
        """, UUID.randomUUID(), accountId, itemId, now());
        return Map.of("itemId", itemId, "read", true);
    }

    @Transactional(readOnly = true)
    public List<MemberInboxItem> listInbox(UUID clientId) {
        clients.getClientById(clientId);
        List<MemberInboxItem> items = new ArrayList<>();
        Set<String> readIds = new HashSet<>();
        readIds.addAll(jdbc.query("SELECT item_id FROM member_inbox_reads WHERE client_id=?", (r, n) -> r.getString(1), clientId));

        // 1. Avisos generales y comunicados del club desde gym_announcements
        try {
            items.addAll(jdbc.query("""
                SELECT n.id::text, n.title, n.message, n.category, n.created_at_utc
                FROM gym_announcements n
                WHERE n.is_active = true AND %s
                ORDER BY created_at_utc DESC LIMIT 50
            """.formatted(announcementRecipientSql("(SELECT account_id FROM clients WHERE id=?)")), (r, n) -> new MemberInboxItem(
                    r.getString("id"),
                    clientId.toString(),
                    r.getString("title"),
                    r.getString("message"),
                    r.getString("category") != null ? r.getString("category") : "COMUNICADO",
                    r.getTimestamp("created_at_utc") != null ? r.getTimestamp("created_at_utc").toInstant().toString() : now().toString(),
                    readIds.contains(r.getString("id"))
            ), clientId));
        } catch (Exception ignored) {}

        // 2. Avisos de recordatorios individuales del socio
        items.addAll(jdbc.query("""
            SELECT id, COALESCE(title, notice_title) AS title, COALESCE(message, notice_message) AS message, rule_type, created_at
            FROM sent_reminder_dispatches
            WHERE client_id=? AND channel='APP' AND status='DISPONIBLE'
            ORDER BY created_at DESC LIMIT 100
        """, (r, n) -> new MemberInboxItem(
                r.getString("id"),
                clientId.toString(),
                r.getString("title"),
                r.getString("message"),
                r.getString("rule_type") != null && r.getString("rule_type").startsWith("POST_EXPIRY_") ? "VENCIMIENTO" : "RECORDATORIO",
                r.getTimestamp("created_at").toInstant().toString(),
                readIds.contains(r.getString("id"))
        ), clientId));

        items.addAll(jdbc.query("""
            SELECT e.id,e.title,e.message,e.created_at,e.event_type FROM class_reservation_events e
            JOIN class_reservations r ON r.id=e.reservation_id WHERE r.client_id=?
            ORDER BY e.created_at DESC LIMIT 100
        """, (row, n) -> new MemberInboxItem(row.getString("id"), clientId.toString(), row.getString("title"),
                row.getString("message"), "REPROGRAMADA".equals(row.getString("event_type"))?"HORARIO":"RESERVA", row.getTimestamp("created_at").toInstant().toString(),
                readIds.contains(row.getString("id"))), clientId));

        return items;
    }

    @Transactional
    public Map<String, Object> markInboxRead(UUID clientId, String itemId) {
        lockClient(clientId);
        boolean existsAnnouncement = false;
        try {
            existsAnnouncement = Boolean.TRUE.equals(jdbc.queryForObject(
                """
                SELECT EXISTS(SELECT 1 FROM gym_announcements n WHERE n.id::text=? AND n.is_active AND %s)
                """.formatted(announcementRecipientSql("(SELECT account_id FROM clients WHERE id=?)")), Boolean.class, itemId, clientId));
        } catch (Exception ignored) {}
        boolean existsReminder = false;
        try {
            existsReminder = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM sent_reminder_dispatches
                WHERE id::text=? AND client_id=? AND channel='APP' AND status='DISPONIBLE')
            """, Boolean.class, itemId, clientId));
        } catch (Exception ignored) {}

        boolean existsReservation = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM class_reservation_events e JOIN class_reservations r ON r.id=e.reservation_id
                    WHERE e.id::text=? AND r.client_id=?)
                """, Boolean.class, itemId, clientId));
        boolean existsTransfer=Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM membership_transfer_notices n JOIN clients c ON c.account_id=n.account_id WHERE n.id::text=? AND c.id=?)",Boolean.class,itemId,clientId));
        if (!existsAnnouncement && !existsReminder && !existsReservation && !existsTransfer) {
            throw new ResourceNotFoundException("Aviso no encontrado.");
        }
        jdbc.update("""
            INSERT INTO member_inbox_reads(id, client_id, item_id, read_at_utc) VALUES (?, ?, ?, ?)
            ON CONFLICT(client_id, item_id) DO NOTHING
        """, UUID.randomUUID(), clientId, itemId, now());
        return Map.of("itemId", itemId, "read", true);
    }

    public record DeleteRequestResult(
        String trackingCode,
        String status,
        String message,
        String legalTerm,
        String registeredAtUtc,
        boolean accessRevoked,
        boolean sessionsPurged
    ) {}

    @Transactional(rollbackFor = Exception.class)
    public DeleteRequestResult requestAccountDeletion(UUID clientId, String reason) {
        if (clientId == null) {
            throw new IllegalArgumentException("Identificador de cliente requerido para procesar supresión.");
        }
        lockClient(clientId);

        var clientRows = jdbc.queryForList("SELECT id, status, account_id FROM clients WHERE id = ?", clientId);
        if (clientRows.isEmpty()) {
            throw new NoSuchElementException("Cliente no encontrado con ID: " + clientId);
        }
        var clientRow = clientRows.get(0);
        String currentStatus = (String) clientRow.get("status");
        UUID accountId = (UUID) clientRow.get("account_id");

        // Idempotencia: Si ya está inactivo o en proceso de supresión, retornar estado persistido
        if (!"ACTIVO".equalsIgnoreCase(currentStatus)) {
            var history = jdbc.queryForList(
                "SELECT new_value, changed_at_utc FROM client_changes WHERE client_id = ? AND actor_email = 'SISTEMA_LPDP' AND field_name = 'status' ORDER BY changed_at_utc DESC LIMIT 1",
                clientId
            );
            String existingCode = history.isEmpty() ? "GYM-DEL-PROCESADA" : String.valueOf(history.get(0).get("new_value")).replace("INACTIVO_EXPEDIENTE_", "");
            String timestamp = history.isEmpty() ? now().toString() : String.valueOf(history.get(0).get("changed_at_utc"));
            return new DeleteRequestResult(
                existingCode,
                "YA_REGISTRADA",
                "La solicitud de supresión de datos personales ya se encuentra registrada y los accesos continúan revocados.",
                "10 días hábiles",
                timestamp,
                true,
                true
            );
        }

        String trackingCode = "GYM-DEL-" + Math.abs(UUID.randomUUID().hashCode() % 900000 + 100000);
        String timestamp = now().toString();
        java.time.LocalDateTime nowLocal = java.time.LocalDateTime.now();

        // 1. Revocación de consentimientos en tabla específica y desvinculación activa
        jdbc.update("""
            UPDATE member_consents
            SET whatsapp_consent = false,
                updated_at_utc = ?
            WHERE client_id = ?
        """, now(), clientId);

        // 2. Desactivación de ficha de cliente y retiro de consentimientos
        jdbc.update("""
            UPDATE clients
            SET consent_whatsapp = false,
                status = 'INACTIVO',
                updated_at = ?
            WHERE id = ?
        """, nowLocal, clientId);

        // 3. Desactivación de la cuenta de autenticación y purga inmediata de sesiones activas
        if (accountId != null) {
            jdbc.update("""
                UPDATE accounts
                SET status = 'INACTIVO',
                    updated_at = ?
                WHERE id = ?
            """, nowLocal, accountId);

            jdbc.update("DELETE FROM sessions WHERE account_id = ?", accountId);
        }

        // 4. Invalidación inmediata de credenciales QR dinámicas, favoritos de catálogo y tokens de dispositivos
        jdbc.update("DELETE FROM member_dynamic_qr_tokens WHERE client_id = ?", clientId);
        jdbc.update("DELETE FROM member_favorites WHERE client_id = ?", clientId);
        jdbc.update("DELETE FROM member_device_tokens WHERE client_id = ?", clientId);

        // 5. Auditoría inmutable de trazabilidad de supresión LPDP
        jdbc.update("""
            INSERT INTO client_changes (id, change_id, client_id, actor_email, field_name, previous_value, new_value, changed_at_utc)
            VALUES (?, ?, ?, 'SISTEMA_LPDP', 'status', ?, ?, ?)
        """, UUID.randomUUID(), UUID.randomUUID(), clientId, currentStatus, "INACTIVO_EXPEDIENTE_" + trackingCode, nowLocal);

        return new DeleteRequestResult(
            trackingCode,
            "REGISTRADA",
            "Solicitud de supresión de datos personales registrada conforme a la Ley N° 29733. Las sesiones, credenciales QR y consentimientos han sido revocados.",
            "10 días hábiles",
            timestamp,
            true,
            true
        );
    }

    public record DeviceTokenRegistration(
            @jakarta.validation.constraints.NotBlank(message = "El token de dispositivo es obligatorio")
            @jakarta.validation.constraints.Size(max = 500) String token,
            String platform,
            String deviceModel
    ) {}

    @Transactional
    public Map<String, Object> registerDeviceToken(UUID clientId, DeviceTokenRegistration request, String sessionToken) {
        if (request == null || request.token() == null || request.token().isBlank()) {
            throw new IllegalArgumentException("El token de dispositivo es obligatorio.");
        }
        String platform = (request.platform() != null && !request.platform().isBlank())
                ? request.platform().trim().toUpperCase() : "ANDROID";
        String deviceModel = (request.deviceModel() != null) ? request.deviceModel().trim() : null;

        if (sessionToken == null || !Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM sessions s JOIN clients c ON c.account_id=s.account_id
            WHERE c.id=? AND s.token=? AND s.expires_at>CURRENT_TIMESTAMP AND c.status='ACTIVO')
        """, Boolean.class, clientId, sessionToken))) {
            throw new org.springframework.security.access.AccessDeniedException("Sesión del dispositivo no válida.");
        }
        String token = request.token().trim();
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", token);
        jdbc.update("UPDATE member_device_tokens SET is_active=false, updated_at_utc=CURRENT_TIMESTAMP WHERE device_token=? AND client_id<>?", token, clientId);

        jdbc.update("""
            INSERT INTO member_device_tokens (client_id, device_token, platform, device_model, session_token, is_active, updated_at_utc)
            VALUES (?, ?, ?, ?, ?, true, CURRENT_TIMESTAMP)
            ON CONFLICT (client_id, device_token)
            DO UPDATE SET is_active = true, updated_at_utc = CURRENT_TIMESTAMP,
                          platform = EXCLUDED.platform, device_model = EXCLUDED.device_model, session_token = EXCLUDED.session_token
        """, clientId, token, platform, deviceModel, sessionToken);

        return Map.of("registered", true, "platform", platform);
    }

    @Transactional
    public Map<String, Object> registerDeviceToken(UUID clientId, DeviceTokenRegistration request) {
        return registerDeviceToken(clientId, request, null);
    }

    @Transactional
    public Map<String, Object> unregisterDeviceToken(String email, DeviceTokenRegistration request, String sessionToken) {
        if (request == null || request.token() == null || request.token().isBlank()) {
            throw new IllegalArgumentException("El token de dispositivo es obligatorio.");
        }
        String token = request.token().trim();
        UUID clientId = ownClient(email);
        if (sessionToken != null) {
            jdbc.update("UPDATE member_device_tokens SET is_active = false, updated_at_utc = CURRENT_TIMESTAMP WHERE device_token = ? AND client_id=? AND session_token=?", token, clientId, sessionToken);
        } else {
            jdbc.update("UPDATE member_device_tokens SET is_active = false, updated_at_utc = CURRENT_TIMESTAMP WHERE device_token = ? AND client_id=?", token, clientId);
        }
        return Map.of("unregistered", true);
    }

    @Transactional
    public Map<String, Object> unregisterDeviceToken(String email, DeviceTokenRegistration request) {
        return unregisterDeviceToken(email, request, null);
    }
}
