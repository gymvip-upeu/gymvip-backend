package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.repository.MembershipRepository;
import com.gymvip.security.TenantScopeResolver;
import com.gymvip.service.MemberWorkspaceService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.stream.Collectors;
import com.gymvip.security.PermissionCatalog;

@Service
public class ClassReservationsService {
    private static final ZoneId LIMA = ZoneId.of("America/Lima");
    private final JdbcTemplate jdbc;
    private final TenantScopeResolver scope;
    private final MemberWorkspaceService members;
    private final MembershipRepository memberships;
    private final Clock clock;
    private final OperationalSchedule calendar;
    private final ScheduleChangeJournal journal;

    public ClassReservationsService(JdbcTemplate jdbc,TenantScopeResolver scope,MemberWorkspaceService members,MembershipRepository memberships,Clock clock){this(jdbc,scope,members,memberships,clock,new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules());}
    @org.springframework.beans.factory.annotation.Autowired
    public ClassReservationsService(JdbcTemplate jdbc,TenantScopeResolver scope,MemberWorkspaceService members,MembershipRepository memberships,Clock clock,com.fasterxml.jackson.databind.ObjectMapper mapper){
        this.jdbc=jdbc;this.scope=scope;this.members=members;this.memberships=memberships;this.clock=clock;this.calendar=new OperationalSchedule(jdbc);this.journal=new ScheduleChangeJournal(jdbc,mapper,clock);
    }
    public record ClassItem(UUID id, UUID branchId, String branchName, String title, String category,
                            String trainerName, String startsAt, int durationMinutes, int capacity, String status,
                            int reservedCount, boolean reservedByMe, String myReservationStatus, UUID spaceId, String spaceName,
                            int waitingCount, Integer myWaitlistPosition, UUID myReservationId, int revision, boolean manageableByMe) {
        public ClassItem(UUID id, UUID branchId, String branchName, String title, String category,
                         String trainerName, String startsAt, int durationMinutes, int capacity, String status,
                         int reservedCount, boolean reservedByMe, String myReservationStatus, UUID spaceId, String spaceName) {
            this(id, branchId, branchName, title, category, trainerName, startsAt, durationMinutes, capacity, status,
                    reservedCount, reservedByMe, myReservationStatus, spaceId, spaceName, 0, null, null, 0, false);
        }
        public ClassItem(UUID id, UUID branchId, String branchName, String title, String category,
                         String trainerName, String startsAt, int durationMinutes, int capacity, String status,
                         int reservedCount, boolean reservedByMe, String myReservationStatus) {
            this(id, branchId, branchName, title, category, trainerName, startsAt, durationMinutes, capacity, status,
                    reservedCount, reservedByMe, myReservationStatus, null, null);
        }
    }
    public record ReservationItem(UUID id, String memberName, String status, String reservedAt, String cancelledAt, Integer waitlistPosition) {
        public ReservationItem(UUID id, String memberName, String status, String reservedAt, String cancelledAt) {
            this(id, memberName, status, reservedAt, cancelledAt, null);
        }
    }
    public record ClassNotice(UUID id, UUID classId, String classTitle, String branchName, String eventType, String createdAt) {}
    public record Trainer(UUID id, String name) {}
    private record ClassRow(UUID id, UUID organizationId, UUID branchId, UUID trainerId, String title,
                            LocalDateTime startsAt, int capacity, String status, int durationMinutes, int revision, UUID spaceId) {}
    private record Reservation(UUID id, UUID clientId, String status) {}

    @Transactional(readOnly = true)
    public List<ClassItem> list(String email) { return list(email,null,null); }

    public List<ClassItem> list(String email, UUID requestedOrganization, UUID requestedBranch) {
        Account actor = scope.resolveActorByEmail(email);
        boolean member = canonicalRoles(actor).contains("CLIENTE")&&!scope.isGlobalPlatformRole(actor);
        UUID clientId = member ? members.ownClient(email) : null;
        var selected=member?scope.memberScope(actor,members.registeredBranch(clientId),requestedOrganization,requestedBranch)
                :scope.operationalScopeForActor(actor,requestedOrganization,requestedBranch);
        UUID branchId=selected.branchId(),organization=selected.organizationId();
        boolean companyWide=!member&&branchId==null;
        return jdbc.query("""
                SELECT c.id,c.branch_id,b.name AS branch_name,c.title,c.category,c.trainer_name,c.starts_at,
                    c.duration_minutes,c.capacity,c.status,
                    (SELECT COUNT(*) FROM class_reservations r WHERE r.class_id=c.id AND r.status='RESERVADA') AS reserved_count,
                    r.status AS own_status,r.id AS own_id,c.space_id,s.name AS space_name,c.revision,c.trainer_account_id,
                    (SELECT COUNT(*) FROM class_reservations w WHERE w.class_id=c.id AND w.status='LISTA_ESPERA') AS waiting_count,
                    CASE WHEN r.status='LISTA_ESPERA' THEN (SELECT COUNT(*) FROM class_reservations w
                        WHERE w.class_id=c.id AND w.status='LISTA_ESPERA' AND (w.reserved_at,w.id)<=(r.reserved_at,r.id)) END AS own_position
                FROM gym_classes c
                JOIN branches b ON b.id=c.branch_id AND b.status='ACTIVO'
                LEFT JOIN training_spaces s ON s.id=c.space_id AND s.branch_id=c.branch_id
                LEFT JOIN class_reservations r ON r.class_id=c.id AND r.client_id=? AND r.status IN ('RESERVADA','LISTA_ESPERA')
                WHERE b.organization_id=? AND (? OR c.branch_id=?)
                  AND (NOT ? OR (c.status='PROGRAMADA' AND c.starts_at>?))
                ORDER BY c.starts_at,c.id
                """, (rs, row) -> {
            String status = rs.getString("own_status");
            return new ClassItem(rs.getObject("id", UUID.class), rs.getObject("branch_id", UUID.class),
                    rs.getString("branch_name"), rs.getString("title"), rs.getString("category"),
                    rs.getString("trainer_name"), lima(rs.getObject("starts_at", LocalDateTime.class)),
                    rs.getInt("duration_minutes"), rs.getInt("capacity"), rs.getString("status"),
                    rs.getInt("reserved_count"), status != null, status, rs.getObject("space_id", UUID.class), rs.getString("space_name"),
                    rs.getInt("waiting_count"), rs.getObject("own_position") == null ? null : rs.getInt("own_position"),
                    rs.getObject("own_id", UUID.class), rs.getInt("revision"),
                    !member && (!ownClassesOnly(actor) || actor.getId().equals(rs.getObject("trainer_account_id", UUID.class))));
        }, clientId, organization, companyWide, branchId, member, now());
    }

    public UUID authorizedBranch(String email,UUID organization,UUID branch) {
        var selected=scope.operationalScopeForActor(scope.resolveActorByEmail(email),organization,branch);
        if (selected.branchId()==null) throw new IllegalArgumentException("Selecciona una sede para la clase.");
        return selected.branchId();
    }

    public List<ReservationItem> roster(String email,UUID id,UUID organization,UUID branch) {
        var selected=scope.operationalScopeForActor(scope.resolveActorByEmail(email),organization,branch);
        var course=loadClass(id,false);
        if (!selected.organizationId().equals(course.organizationId()) || selected.branchId()!=null && !selected.branchId().equals(course.branchId()))
            throw new AccessDeniedException("Clase fuera de la empresa o sede seleccionada.");
        return roster(email,id);
    }

    @Transactional(readOnly = true)
    public List<Trainer> trainers(String email, UUID requestedBranch) {
        Account actor = scope.resolveActorByEmail(email);
        UUID branch = scope.effectiveBranchId(actor, requestedBranch);
        return jdbc.query("""
                SELECT a.id, COALESCE(NULLIF(TRIM(CONCAT_WS(' ', a.first_name,a.last_name)),''),'Entrenador') AS name
                FROM accounts a JOIN branches b ON b.id=a.primary_branch_id
                WHERE b.id=? AND a.organization_id=b.organization_id AND a.status='ACTIVO'
                AND EXISTS (SELECT 1 FROM account_roles ar WHERE ar.account_id=a.id AND ar.role_id IN ('ENTRENADOR','ENTRENADOR_JEFE'))
                ORDER BY name,a.id
                """, (rs, i) -> new Trainer(rs.getObject(1, UUID.class), rs.getString(2)), branch);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String, Object> create(String email, UUID requestedBranch, String title, String category,
                                      UUID trainerId, String trainerName, LocalDateTime startsAt, int duration, int capacity) {
        return create(email, requestedBranch, title, category, trainerId, trainerName, startsAt, duration, capacity, null);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String, Object> create(String email, UUID requestedBranch, String title, String category,
                                      UUID trainerId, String trainerName, LocalDateTime startsAt, int duration, int capacity, UUID spaceId) {
        Account actor = scope.resolveActorByEmail(email);
        UUID branch = scope.effectiveBranchId(actor, requestedBranch);
        if (!startsAt.isAfter(now())) throw new IllegalArgumentException("La clase debe comenzar en una fecha futura.");
        if (duration < 15 || duration > 480 || capacity < 1 || capacity > 1000) throw new IllegalArgumentException("Revisa la duración y el cupo de la clase.");
        UUID organization=jdbc.queryForObject("SELECT organization_id FROM branches WHERE id=?",UUID.class,branch);
        calendar.lockOrganization(organization);
        if (spaceId != null) requireAvailableSpace(spaceId, branch, startsAt, duration, capacity);
        String name = trainerName;
        if (trainerId != null) {
            UUID selectedTrainer = trainerId;
            name = trainers(email, branch).stream().filter(coach -> coach.id().equals(selectedTrainer)).map(Trainer::name)
                    .findFirst().orElseThrow(() -> new IllegalArgumentException("El entrenador debe estar activo en esa sede."));
        } else if (actor.getRoles().contains("ENTRENADOR") || actor.getRoles().contains("ENTRENADOR_JEFE")) {
            trainerId = actor.getId();
        } else {
            throw new IllegalArgumentException("Selecciona un entrenador asignado a esa sede.");
        }
        calendar.require(calendar.classIssues(organization,branch,trainerId,startsAt,startsAt.plusMinutes(duration),null));
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO gym_classes(id,organization_id,branch_id,title,category,trainer_name,trainer_account_id,
                    starts_at,duration_minutes,capacity,status,space_id)
                SELECT ?,b.organization_id,b.id,?,?,?,?,?,?,?,'PROGRAMADA',? FROM branches b WHERE b.id=?
                """, id, title.trim(), category.trim(), name == null || name.isBlank() ? "Entrenador" : name.trim(),
                trainerId, startsAt, duration, capacity, spaceId, branch);
        return Map.of("id", id, "status", "PROGRAMADA");
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String, Object> reserve(String email, UUID classId) {
        return reserve(email, classId, null);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String, Object> reserve(String email, UUID classId, UUID requestId) {
        UUID client = members.ownClient(email);
        Account actor = scope.resolveActorByEmail(email);
        ClassRow preview = loadClass(classId,false);requireMemberScope(actor,client,preview);calendar.lockOrganization(preview.organizationId());
        ClassRow course = loadClass(classId, true);
        requireMemberScope(actor, client, course);
        requireActiveMember(client, course);
        if (requestId != null) {
            var previous = jdbc.query("SELECT r.id,r.client_id,r.status,r.class_id FROM class_reservation_requests q JOIN class_reservations r ON r.id=q.reservation_id WHERE q.client_id=? AND q.request_id=?",
                    (rs, row) -> {
                        if (!classId.equals(rs.getObject("class_id", UUID.class))) throw new ConflictException("Este intento corresponde a otra clase.");
                        return mapReservation(rs, row);
                    }, client, requestId);
            if (!previous.isEmpty()) return reservationResult(previous.getFirst(), classId);
        }
        if (!"PROGRAMADA".equals(course.status()) || !course.startsAt().isAfter(now())) {
            throw new ConflictException("Las reservas de esta clase ya cerraron.");
        }
        if (!memberships.canAttendAt(client,course.startsAt().toLocalDate())) {
            throw new ConflictException("Se requiere cobertura válida para la fecha de clase y sesiones disponibles cuando corresponda.");
        }
        var current = openReservation(classId, client);
        if (current != null) {
            recordRequest(client, requestId, classId, current.id());
            return reservationResult(current, classId);
        }
        calendar.require(calendar.classIssues(course.organizationId(),course.branchId(),course.trainerId(),course.startsAt(),course.startsAt().plusMinutes(course.durationMinutes()),course.id()));
        promoteNext(course);
        Integer occupied = jdbc.queryForObject(
                "SELECT COUNT(*) FROM class_reservations WHERE class_id=? AND status='RESERVADA'", Integer.class, classId);
        String status = occupied != null && occupied >= course.capacity() ? "LISTA_ESPERA" : "RESERVADA";
        if ("RESERVADA".equals(status) && overlaps(client, course)) throw new ConflictException("Ya tienes una clase confirmada o una cita de beneficios en ese horario.");
        Reservation reservation = new Reservation(UUID.randomUUID(), client, status);
        jdbc.update("INSERT INTO class_reservations(id,class_id,client_id,status,reserved_at) VALUES (?,?,?,?,?)",
                reservation.id(), classId, client, status, now());
        recordRequest(client, requestId, classId, reservation.id());
        notifyReservation(course, reservation, status);
        return reservationResult(reservation, classId);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String, Object> cancel(String email, UUID classId) {
        return cancel(email, classId, null);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String, Object> cancel(String email, UUID classId, UUID expectedReservationId) {
        UUID client = members.ownClient(email);
        ClassRow preview=loadClass(classId,false);requireMemberScope(scope.resolveActorByEmail(email),client,preview);calendar.lockOrganization(preview.organizationId());
        ClassRow course = loadClass(classId, true);
        requireMemberScope(scope.resolveActorByEmail(email), client, course);
        Reservation reservation = openReservation(classId, client);
        if (expectedReservationId != null) {
            var target = jdbc.query("SELECT id,client_id,status FROM class_reservations WHERE id=? AND class_id=? AND client_id=?",
                    ClassReservationsService::mapReservation, expectedReservationId, classId, client).stream().findFirst()
                    .orElseThrow(() -> new ResourceNotFoundException("Reserva no encontrada."));
            if ("CANCELADA".equals(target.status())) return Map.of("classId", classId, "cancelled", true);
            if (reservation == null || !expectedReservationId.equals(reservation.id())) throw new ConflictException("La reserva cambió. Actualiza las clases.");
        }
        if (reservation == null) return Map.of("classId", classId, "cancelled", false);
        if (!course.startsAt().isAfter(now()) || !"PROGRAMADA".equals(course.status())) throw new ConflictException("La cancelación de esta clase ya cerró.");
        jdbc.update("UPDATE class_reservations SET status='CANCELADA',cancelled_at=? WHERE id=?", now(), reservation.id());
        notifyReservation(course, reservation, "CANCELADA");
        if (course.startsAt().isAfter(now()) && "PROGRAMADA".equals(course.status())) {
            promoteNext(course);
        }
        return Map.of("classId", classId, "cancelled", true);
    }

    @Transactional(readOnly = true)
    public List<ReservationItem> roster(String email, UUID classId) {
        Account actor = scope.resolveActorByEmail(email);
        ClassRow course = loadClass(classId, false);
        scope.effectiveOrganizationId(actor, course.organizationId());
        scope.effectiveBranchId(actor, course.branchId());
        if (ownClassesOnly(actor) && !actor.getId().equals(course.trainerId())) {
            throw new AccessDeniedException("Solo puedes consultar la lista de tus clases asignadas.");
        }
        return jdbc.query("""
                SELECT r.id, r.status, r.reserved_at, r.cancelled_at,
                       CASE WHEN r.status='LISTA_ESPERA' THEN (SELECT COUNT(*) FROM class_reservations w
                         WHERE w.class_id=r.class_id AND w.status='LISTA_ESPERA' AND (w.reserved_at,w.id)<=(r.reserved_at,r.id)) END AS position,
                       TRIM(CONCAT_WS(' ',c.first_name,c.last_name)) AS member_name
                FROM class_reservations r JOIN clients c ON c.id=r.client_id
                JOIN branches b ON b.id=COALESCE(c.branch_id,(SELECT a.primary_branch_id FROM accounts a WHERE a.id=c.account_id))
                WHERE r.class_id=? AND b.organization_id=?
                ORDER BY r.reserved_at,r.id
                """, (rs, row) -> new ReservationItem(rs.getObject("id", UUID.class),
                rs.getString("member_name"), rs.getString("status"),
                lima(rs.getObject("reserved_at", LocalDateTime.class)),
                lima(rs.getObject("cancelled_at", LocalDateTime.class)), rs.getObject("position") == null ? null : rs.getInt("position")),
                classId, course.organizationId());
    }

    @Transactional(readOnly = true)
    public List<ClassNotice> notices(String email) {
        return notices(email, null, null);
    }

    @Transactional(readOnly = true)
    public List<ClassNotice> notices(String email, UUID organizationId, UUID branchId) {
        Account actor = scope.resolveActorByEmail(email);
        var selectedScope = scope.operationalScopeForActor(actor, organizationId, branchId);
        boolean companyWide = scope.isCompanyWideRole(actor);
        Set<String> roles = canonicalRoles(actor);
        boolean allBranchClasses = companyWide || roles.contains("GERENTE_SEDE")
                || roles.contains("RECEPCION") || roles.contains("ENTRENADOR_JEFE");
        UUID branch = selectedScope.branchId();
        return jdbc.query("""
                SELECT e.id,c.id AS class_id,c.title,b.name AS branch_name,e.event_type,e.created_at
                FROM class_reservation_events e
                JOIN class_reservations r ON r.id=e.reservation_id
                JOIN gym_classes c ON c.id=r.class_id
                JOIN branches b ON b.id=c.branch_id AND b.status='ACTIVO'
                WHERE b.organization_id=? AND (? OR b.id=?) AND (? OR c.trainer_account_id=?)
                AND e.created_at>CURRENT_TIMESTAMP-INTERVAL '30 days'
                ORDER BY e.created_at DESC,e.id DESC LIMIT 40
                """, (rs, row) -> new ClassNotice(rs.getObject("id", UUID.class), rs.getObject("class_id", UUID.class),
                rs.getString("title"), rs.getString("branch_name"), rs.getString("event_type"),
                rs.getObject("created_at", java.time.OffsetDateTime.class).atZoneSameInstant(LIMA).toOffsetDateTime().toString()),
                selectedScope.organizationId(), branch == null, branch, allBranchClasses, actor.getId());
    }

    private void promoteNext(ClassRow course) {
        if(!calendar.classIssues(course.organizationId(),course.branchId(),course.trainerId(),course.startsAt(),course.startsAt().plusMinutes(course.durationMinutes()),course.id()).isEmpty())return;
        var waiting = jdbc.query("""
                SELECT r.id,r.client_id,r.status FROM class_reservations r
                JOIN clients c ON c.id=r.client_id AND c.status='ACTIVO'
                JOIN accounts a ON a.id=c.account_id AND a.status='ACTIVO'
                WHERE r.class_id=? AND r.status='LISTA_ESPERA'
                AND COALESCE(c.branch_id,a.primary_branch_id)=?
                AND (a.organization_id IS NULL OR a.organization_id=?)
                ORDER BY r.reserved_at,r.id
                """, ClassReservationsService::mapReservation, course.id(), course.branchId(), course.organizationId());
        int occupied = jdbc.queryForObject("SELECT COUNT(*) FROM class_reservations WHERE class_id=? AND status='RESERVADA'", Integer.class, course.id());
        for (Reservation item : waiting) {
            if (occupied >= course.capacity()) break;
            if (!memberships.canAttendAt(item.clientId(),course.startsAt().toLocalDate()) || overlaps(item.clientId(), course)) continue;
            jdbc.update("UPDATE class_reservations SET status='RESERVADA' WHERE id=? AND status='LISTA_ESPERA'", item.id());
            notifyReservation(course, item, "PROMOVIDA");
            occupied++;
        }
    }

    private ClassRow loadClass(UUID id, boolean lock) {
        if (lock) {
            // One branch lock coordinates overlapping classes and FIFO promotion without another queue/service.
            UUID branch = jdbc.query("SELECT branch_id FROM gym_classes WHERE id=?", (rs, row) -> rs.getObject(1, UUID.class), id)
                    .stream().findFirst().orElseThrow(() -> new ResourceNotFoundException("Clase no encontrada."));
            if (jdbc.queryForList("SELECT id FROM branches WHERE id=? AND status='ACTIVO' FOR UPDATE", branch).isEmpty())
                throw new ResourceNotFoundException("Sede no disponible.");
        }
        return jdbc.query("""
                SELECT c.id,b.organization_id,c.branch_id,c.trainer_account_id,c.title,c.starts_at,c.capacity,c.status,c.duration_minutes,c.revision,c.space_id
                FROM gym_classes c JOIN branches b ON b.id=c.branch_id AND b.status='ACTIVO' WHERE c.id=?
                """ + (lock ? " FOR UPDATE OF c" : ""), (rs, row) -> new ClassRow(rs.getObject(1, UUID.class),
                rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getObject(4, UUID.class),
                rs.getString(5), rs.getObject(6, LocalDateTime.class), rs.getInt(7), rs.getString(8), rs.getInt(9), rs.getInt(10),rs.getObject(11,UUID.class)), id)
                .stream().findFirst().orElseThrow(() -> new ResourceNotFoundException("Clase no encontrada."));
    }

    private void requireAvailableSpace(UUID spaceId,UUID branchId,LocalDateTime startsAt,int duration,int capacity){requireAvailableSpace(spaceId,branchId,startsAt,duration,capacity,null);}
    private void requireAvailableSpace(UUID spaceId, UUID branchId, LocalDateTime startsAt, int duration, int capacity,UUID excludeClass) {
        // All assignments and space updates lock this row, so concurrent class creation cannot double-book it.
        var spaces = jdbc.queryForList("SELECT capacity,status FROM training_spaces WHERE id=? AND branch_id=? FOR UPDATE", spaceId, branchId);
        if (spaces.isEmpty()) throw new ResourceNotFoundException("Espacio no encontrado en la sede seleccionada.");
        var space = spaces.getFirst();
        if (!"ACTIVO".equals(space.get("status"))) throw new ConflictException("El espacio no está activo.");
        if (capacity > ((Number) space.get("capacity")).intValue()) throw new IllegalArgumentException("El cupo de la clase supera el aforo del espacio.");
        boolean occupied = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM gym_classes WHERE space_id=? AND status='PROGRAMADA' AND (?::uuid IS NULL OR id<>?)
                    AND starts_at < ? AND starts_at + duration_minutes * INTERVAL '1 minute' > ?)
                """, Boolean.class, spaceId, excludeClass, excludeClass, startsAt.plusMinutes(duration), startsAt));
        if (occupied) throw new ConflictException("El espacio ya tiene una clase en ese horario. Elige otro horario o espacio.");
    }

    private Reservation openReservation(UUID classId, UUID client) {
        return jdbc.query("""
                SELECT id,client_id,status FROM class_reservations
                WHERE class_id=? AND client_id=? AND status IN ('RESERVADA','LISTA_ESPERA')
                """, ClassReservationsService::mapReservation, classId, client).stream().findFirst().orElse(null);
    }

    private static Reservation mapReservation(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Reservation(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3));
    }

    private void requireMemberScope(Account actor, UUID clientId, ClassRow course) {
        scope.effectiveOrganizationId(actor, course.organizationId());
        if (!Objects.equals(scope.memberBranch(actor, members.registeredBranch(clientId)), course.branchId())) {
            throw new AccessDeniedException("La clase pertenece a otra sede.");
        }
    }

    private void notifyReservation(ClassRow course, Reservation reservation, String event) {
        String title = switch (event) {
            case "RESERVADA" -> "Reserva confirmada";
            case "PROMOVIDA" -> "Tu clase ya tiene cupo";
            case "CANCELADA" -> "Reserva cancelada";
            default -> "Estás en lista de espera";
        };
        String message = course.title() + " · " + course.startsAt().format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"));
        UUID id = UUID.randomUUID();
        int inserted = jdbc.update("""
                INSERT INTO class_reservation_events(id,reservation_id,event_type,title,message)
                VALUES (?,?,?,?,?) ON CONFLICT(reservation_id,event_type,class_revision) DO NOTHING
                """, id, reservation.id(), event, title, message);
        if (inserted > 0) jdbc.update("""
                INSERT INTO notification_outbox(id,idempotency_key,channel,recipient,title,payload,inbox_item_id)
                VALUES (?,?,'PUSH',?,'GYM VIP','Nuevo aviso disponible',?)
                ON CONFLICT(idempotency_key) DO NOTHING
                """, UUID.randomUUID(), "class_notice_" + id, reservation.clientId().toString(), id.toString());
    }

    private Map<String, Object> reservationResult(Reservation item, UUID classId) {
        var result = new LinkedHashMap<String, Object>();
        result.put("reservationId", item.id()); result.put("classId", classId); result.put("status", item.status());
        if ("LISTA_ESPERA".equals(item.status())) result.put("waitlistPosition", jdbc.queryForObject("""
                SELECT COUNT(*) FROM class_reservations w JOIN class_reservations me ON me.id=?
                WHERE w.class_id=me.class_id AND w.status='LISTA_ESPERA' AND (w.reserved_at,w.id)<=(me.reserved_at,me.id)
                """, Integer.class, item.id()));
        return result;
    }

    private void requireActiveMember(UUID client, ClassRow course) {
        boolean active = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM clients c JOIN accounts a ON a.id=c.account_id
                    WHERE c.id=? AND c.status='ACTIVO' AND a.status='ACTIVO'
                    AND COALESCE(c.branch_id,a.primary_branch_id)=? AND (a.organization_id IS NULL OR a.organization_id=?))
                """, Boolean.class, client, course.branchId(), course.organizationId()));
        if (!active) throw new ConflictException("Tu ficha y cuenta deben estar activas y asignadas a esta sede.");
    }

    private void recordRequest(UUID client, UUID requestId, UUID classId, UUID reservationId) {
        if (requestId != null) jdbc.update("INSERT INTO class_reservation_requests(client_id,request_id,class_id,reservation_id) VALUES (?,?,?,?)",
                client, requestId, classId, reservationId);
    }

    private boolean overlaps(UUID client, ClassRow course) {
        return calendar.memberConflict(client,course.id(),course.startsAt(),course.startsAt().plusMinutes(course.durationMinutes()));
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String, Object> cancelScheduledClass(String email, UUID classId, UUID organization, UUID branch,
                                                    int expectedRevision, String reason) {
        Account actor = scope.resolveActorByEmail(email);
        var selected = scope.operationalScopeForActor(actor, organization, branch);
        ClassRow preview=loadClass(classId,false);
        if(!selected.organizationId().equals(preview.organizationId())||selected.branchId()!=null&&!selected.branchId().equals(preview.branchId())||ownClassesOnly(actor)&&!actor.getId().equals(preview.trainerId()))throw new AccessDeniedException("Clase fuera de tu ámbito autorizado.");
        calendar.lockOrganization(preview.organizationId());
        ClassRow course = loadClass(classId, true);
        if (!selected.organizationId().equals(course.organizationId()) || selected.branchId()!=null && !selected.branchId().equals(course.branchId()))
            throw new AccessDeniedException("Clase fuera de la empresa o sede seleccionada.");
        if (ownClassesOnly(actor) && !actor.getId().equals(course.trainerId()))
            throw new AccessDeniedException("Solo puedes cancelar tus clases asignadas.");
        if (reason == null || reason.trim().length()<5 || reason.trim().length()>300) throw new IllegalArgumentException("Indica un motivo de 5 a 300 caracteres.");
        if ("CANCELADA".equals(course.status())) {
            boolean replay = Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM training_class_cancellations WHERE class_id=? AND cancelled_by=? AND previous_revision=? AND reason=?)",
                    Boolean.class, classId, actor.getId(), expectedRevision, reason.trim()));
            if (replay) return Map.of("classId", classId, "status", "CANCELADA", "revision", course.revision());
            throw new ConflictException("La clase ya fue cancelada. Actualiza el listado.");
        }
        if (!"PROGRAMADA".equals(course.status()) || !course.startsAt().isAfter(now())) throw new ConflictException("Solo puedes cancelar clases programadas que aún no comienzan.");
        if (expectedRevision!=course.revision()) throw new ConflictException("La clase cambió. Actualiza antes de cancelar.");
        var reservations = jdbc.query("SELECT id,client_id,status FROM class_reservations WHERE class_id=? AND status IN ('RESERVADA','LISTA_ESPERA')", ClassReservationsService::mapReservation, classId);
        jdbc.update("UPDATE gym_classes SET status='CANCELADA',revision=revision+1 WHERE id=?", classId);
        jdbc.update("INSERT INTO training_class_cancellations(class_id,cancelled_by,reason,previous_revision) VALUES (?,?,?,?)", classId, actor.getId(), reason.trim(), expectedRevision);
        jdbc.update("UPDATE class_reservations SET status='CANCELADA',cancelled_at=? WHERE class_id=? AND status IN ('RESERVADA','LISTA_ESPERA')", now(), classId);
        for (Reservation reservation : reservations) notifyReservation(course, reservation, "CANCELADA");
        return Map.of("classId", classId, "status", "CANCELADA", "revision", course.revision()+1);
    }

    public record RescheduleCommand(UUID requestId,int expectedRevision,String action,String startsAtLima,int durationMinutes,String reason,boolean confirmed){}
    private Account scheduleActor(org.springframework.security.core.Authentication auth,boolean write){
        var a=scope.resolveActor(auth);
        boolean manage=OrderFinanceScope.has(auth,"training.classes.manage")&&PermissionCatalog.hasPermission(a.getRoles(),"training.classes.manage");
        boolean roster=OrderFinanceScope.has(auth,"training.classes.roster")&&PermissionCatalog.hasPermission(a.getRoles(),"training.classes.roster");
        boolean permission=write?manage:manage||roster;
        if(!permission||!"ACTIVO".equals(a.getStatus())||a.isMustChangePassword()||a.isDirectoryOnly()||canonicalRoles(a).contains("CLIENTE")||canonicalRoles(a).contains("SOPORTE_PLATAFORMA"))throw new AccessDeniedException("Tu cuenta no permite esta operación de clases.");return a;
    }
    private ClassRow scheduleClass(Account actor,UUID id,UUID org,UUID branch,boolean lock){
        if(branch==null)throw new IllegalArgumentException("Selecciona la sede de la clase.");
        var selected=scope.operationalScopeForActor(actor,org,branch);var c=loadClass(id,lock);
        if(!selected.organizationId().equals(c.organizationId())||!selected.branchId().equals(c.branchId())||ownClassesOnly(actor)&&!actor.getId().equals(c.trainerId()))throw new AccessDeniedException("Clase fuera de tu ámbito autorizado.");return c;
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public ScheduleChangeJournal.Result reschedule(org.springframework.security.core.Authentication auth,UUID id,UUID organization,UUID branch,RescheduleCommand input){
        var actor=scheduleActor(auth,true);String reason=ScheduleChangeJournal.validate(input.requestId(),input.expectedRevision(),input.reason(),input.confirmed());
        if(!"RESCHEDULE".equals(input.action()))throw new IllegalArgumentException("Selecciona reprogramar clase.");
        var first=scheduleClass(actor,id,organization,branch,false);calendar.lockOrganization(first.organizationId());
        var previous=journal.begin(actor.getId(),first.organizationId(),first.branchId(),"CLASS",id,input.requestId(),input);if(previous!=null)return previous;
        // Clients precede branch/class locks, matching transfers and other member operations.
        jdbc.queryForList("SELECT c.id FROM clients c JOIN class_reservations r ON r.client_id=c.id WHERE r.class_id=? AND r.status='RESERVADA' ORDER BY c.id FOR UPDATE OF c",id);
        var course=scheduleClass(actor,id,organization,branch,true);
        if(!"PROGRAMADA".equals(course.status())||!course.startsAt().isAfter(now())||course.revision()!=input.expectedRevision())throw new ConflictException("La clase cambió, comenzó o ya no permite reprogramar. Actualiza el listado.");
        var start=ScheduleChangeJournal.minute(input.startsAtLima());int duration=input.durationMinutes();
        if(!start.isAfter(now())||start.isAfter(now().plusDays(366))||duration<15||duration>480)throw new IllegalArgumentException("Elige una fecha futura hasta366 días y duración de15 a480 minutos.");
        if(start.equals(course.startsAt())&&duration==course.durationMinutes())throw new IllegalArgumentException("No hay cambios de horario para guardar.");
        calendar.require(calendar.classIssues(course.organizationId(),course.branchId(),course.trainerId(),start,start.plusMinutes(duration),id));
        if(course.spaceId()!=null)requireAvailableSpace(course.spaceId(),course.branchId(),start,duration,course.capacity(),id);
        var confirmed=jdbc.queryForList("SELECT client_id FROM class_reservations WHERE class_id=? AND status='RESERVADA' ORDER BY client_id",UUID.class,id);
        for(UUID client:confirmed){
            boolean active=Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM clients c JOIN accounts a ON a.id=c.account_id WHERE c.id=? AND c.status='ACTIVO' AND a.status='ACTIVO' AND COALESCE(c.branch_id,a.primary_branch_id)=? AND (a.organization_id IS NULL OR a.organization_id=?))",Boolean.class,client,course.branchId(),course.organizationId()));
            if(!active||!memberships.canAttendAt(client,start.toLocalDate())||calendar.memberConflict(client,id,start,start.plusMinutes(duration)))throw new com.gymvip.exception.ScheduleConflictException(com.gymvip.model.ScheduleIssue.PARTICIPANT_UNAVAILABLE);
        }
        String before=classSnapshot(id);int revision=input.expectedRevision()+1;
        jdbc.update("UPDATE gym_classes SET starts_at=?,duration_minutes=?,revision=? WHERE id=?",start,duration,revision,id);
        String message=course.title()+" · Nueva fecha: "+start.format(DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm"))+" (Lima) · "+duration+" minutos. Consulta tus reservas.";
        journal.event(actor.getId(),course.organizationId(),course.branchId(),"CLASS",id,revision,"RESCHEDULE",reason,before,classSnapshot(id),course.trainerId(),"Clase reprogramada",message);
        jdbc.update("""
            WITH inserted AS (
                INSERT INTO class_reservation_events(id,reservation_id,event_type,title,message,class_revision)
                SELECT gen_random_uuid(),r.id,'REPROGRAMADA','Clase reprogramada',?,? FROM class_reservations r
                WHERE r.class_id=? AND r.status IN ('RESERVADA','LISTA_ESPERA')
                ON CONFLICT(reservation_id,event_type,class_revision) DO NOTHING RETURNING id,reservation_id
            )
            INSERT INTO notification_outbox(id,idempotency_key,channel,recipient,title,payload,inbox_item_id,owner_account_id,owner_client_id)
            SELECT gen_random_uuid(),'class_notice_'||i.id,'PUSH_SCHEDULE',c.account_id::text,'GYM VIP','Nuevo aviso disponible',i.id::text,c.account_id,c.id
            FROM inserted i JOIN class_reservations r ON r.id=i.reservation_id JOIN clients c ON c.id=r.client_id
            WHERE c.account_id IS NOT NULL ON CONFLICT(idempotency_key) DO NOTHING
            """,message,revision,id);
        return journal.finish(actor.getId(),input.requestId(),"CLASS",id,revision,"PROGRAMADA");
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public ScheduleChangeJournal.History scheduleHistory(org.springframework.security.core.Authentication auth,UUID id,UUID org,UUID branch){var actor=scheduleActor(auth,false);var c=scheduleClass(actor,id,org,branch,false);return journal.history(c.organizationId(),c.branchId(),"CLASS",id,c.revision());}
    private String classSnapshot(UUID id){return jdbc.queryForObject("SELECT to_jsonb(c)::text FROM gym_classes c WHERE id=?",String.class,id);}
    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), LIMA);
    }

    private Set<String> canonicalRoles(Account actor) {
        return actor.getRoles().stream().map(PermissionCatalog::canonicalRole).collect(Collectors.toSet());
    }

    private boolean ownClassesOnly(Account actor) {
        Set<String> roles = canonicalRoles(actor);
        return !scope.isCompanyWideRole(actor) && roles.contains("ENTRENADOR") && !roles.contains("ENTRENADOR_JEFE")
                && !roles.contains("GERENTE_SEDE") && !roles.contains("RECEPCION");
    }

    private static String lima(LocalDateTime date) {
        return date == null ? null : date.atZone(LIMA).toOffsetDateTime().toString();
    }
}
