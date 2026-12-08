package com.gymvip.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.entity.Account;
import com.gymvip.dto.DataImportDtos.Diagnostic;
import com.gymvip.model.DataImportPolicy;
import com.gymvip.repository.ImportInventoryRepository;
import com.gymvip.model.DataImportPolicy.Scope;
import com.gymvip.validator.CommercialMediaPolicy;
import com.gymvip.validator.DataImportRowValidation;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

import static com.gymvip.service.DataImportServiceBatches.Outcome;
import static com.gymvip.service.DataImportServiceBatches.Unit;
import static com.gymvip.service.DataImportServiceWorkbook.InputRow;

final class DataImportServiceValidation {
    enum State {
        VALID, EXISTING, ERROR, DUPLICATE, EXCLUDED, PENDING_APPROVAL, PENDING_TRAINER;

        boolean rejected() { return this == ERROR || this == DUPLICATE; }
        boolean pending() { return this == PENDING_APPROVAL || this == PENDING_TRAINER; }
    }

    record RowPlan(InputRow input, Map<String, String> data, State state, String message, UUID organization, UUID branch, Diagnostic diagnostic, UUID supplement) {
        RowPlan(InputRow input,Map<String,String> data,State state,String message,UUID organization,UUID branch) {
            this(input,data,state,message,organization,branch,null,null);
        }
        RowPlan opening(UUID product, boolean initialized) {
            return new RowPlan(input,data,initialized ? State.EXISTING : State.VALID,
                    initialized ? "Este suplemento ya tiene existencias o movimientos en la sede." : null,
                    organization,branch,null,product);
        }
        String sheet() { return input.sheet(); }
        String key() { return input.key(); }
        String company() { return companyKey(input.company()); }
        RowPlan with(State next, String reason, UUID org, UUID site) {
            return new RowPlan(input, data, next, reason, org, site);
        }
        RowPlan with(State next, String reason) { return with(next, reason, organization, branch); }
        RowPlan error(RuntimeException error) { return new RowPlan(input,data,State.ERROR,error.getMessage(),organization,branch,DataImportDiagnostics.forError(error),null); }
    }

    record Organization(UUID id, String taxId, String status) {}
    record Branch(UUID id, String status) {}

    private static final Set<String> COMPANY_WRITES = Set.of("SEDES", "PLANES", "PERFIL_COMERCIAL");
    private static final Set<String> BRANCH_ROWS = Set.of("SEDES", "PERSONAL", "MIEMBROS", "CLASES", "INVENTARIO");
    private static final Set<String> TRAINER_ROLES = Set.of("ENTRENADOR", "ENTRENADOR_JEFE");
    private static final ZoneId LIMA = ZoneId.of("America/Lima");
    private final JdbcTemplate jdbc;
    private final ImportInventoryRepository inventory;
    private final ObjectMapper mapper;
    private final Clock clock;

    DataImportServiceValidation(JdbcTemplate jdbc, ObjectMapper mapper, Clock clock) {
        this.jdbc = jdbc;
        this.inventory = new ImportInventoryRepository(jdbc);
        this.mapper = mapper;
        this.clock = clock.withZone(LIMA);
    }

    static String companyKey(String code) {
        return code.length() <= 60 && code.matches("[a-z0-9][a-z0-9-]*") ? code : "(sin código válido)";
    }

    Map<String, List<RowPlan>> prepareRows(List<InputRow> inputs, Set<String> exclusions, Map<String, Unit> previous,
                                           Scope scope, Account actor) {
        var groups = new LinkedHashMap<String, List<RowPlan>>();
        var all = new ArrayList<RowPlan>();
        var identities = new HashMap<List<String>, Integer>();
        var today = LocalDate.now(clock);
        var now = LocalDateTime.now(clock);
        for (var input : inputs) {
            var plan = new RowPlan(input, new LinkedHashMap<>(input.data()), State.VALID, null, null, null);
            Unit unit = previous.get(plan.company());
            Outcome outcome = unit == null ? null : unit.outcomes().get(plan.key());
            if (exclusions.contains(plan.key())) {
                plan = plan.with(State.EXCLUDED, "Fila excluida de la confirmación.");
            } else if (outcome == Outcome.CREATED || outcome == Outcome.EXISTING || outcome == Outcome.APPROVED) {
                plan = plan.with(State.EXISTING, "Fila procesada previamente en este lote.");
            } else {
                try {
                    if (!input.errors().isEmpty()) throw new IllegalArgumentException(input.errors().getFirst());
                    DataImportRowValidation.validate(plan.sheet(), plan.data(), today, now, mapper);
                    if (plan.sheet().equals("EMPRESAS") && !(scope.platform() && scope.organizationId() == null)) {
                        throw DataImportPolicy.denied();
                    }
                    if (plan.sheet().equals("INVENTARIO") && !DataImportPolicy.inventoryAllowed(actor)) throw DataImportPolicy.denied();
                    if (COMPANY_WRITES.contains(plan.sheet())) scope.requireCompanyWrite();
                    if (plan.sheet().equals("PERSONAL") && !DataImportPolicy.canImportRole(actor, plan.data().get("rol"))) {
                        throw new IllegalArgumentException("El rol no es delegable en este ámbito.");
                    }
                    for (var key : keys(plan)) identities.merge(key, 1, Integer::sum);
                } catch (IllegalArgumentException | AccessDeniedException error) {
                    plan = plan.error(error);
                }
            }
            all.add(plan);
        }
        for (var plan : all) {
            if (plan.state() == State.VALID && keys(plan).stream().anyMatch(key -> identities.getOrDefault(key, 0) > 1)) {
                plan = plan.with(State.DUPLICATE, "Identificador duplicado dentro del archivo.");
            }
            groups.computeIfAbsent(plan.company(), ignored -> new ArrayList<>()).add(plan);
        }
        return groups;
    }

    private static List<List<String>> keys(RowPlan row) {
        var d = row.data();
        String company = row.company(), sheet = row.sheet();
        return switch (sheet) {
            case "INVENTARIO" -> List.of(List.of(sheet,company,d.get("sede_codigo"),d.get("codigo_barras")));
            case "EMPRESAS" -> List.of(List.of(sheet, company), List.of(sheet, "ruc", d.get("ruc")));
            case "SEDES" -> List.of(List.of(sheet, company, d.get("sede_codigo")));
            case "PERSONAL" -> List.of(List.of(sheet, d.get("correo").toLowerCase(Locale.ROOT)));
            case "MIEMBROS" -> List.of(List.of(sheet, d.get("pais"), d.get("tipo_documento"), d.get("numero_documento")));
            case "PLANES" -> List.of(List.of(sheet, company, d.get("nombre").toLowerCase(Locale.ROOT)));
            case "CLASES" -> List.of(List.of(sheet, company, d.get("sede_codigo"), d.get("titulo"), d.get("inicio")));
            case "PERFIL_COMERCIAL" -> List.of(List.of(sheet, company), List.of(sheet, "slug", d.get("slug")));
            default -> throw new IllegalArgumentException("Hoja no compatible.");
        };
    }

    List<RowPlan> resolve(List<RowPlan> rows, Unit previous, Scope scope, String identity, UUID batch, boolean lockTargets) {
        if (rows.stream().noneMatch(row -> row.state() == State.VALID)) return rows;
        String company = rows.getFirst().company();
        var declaration = rows.stream().filter(row -> row.sheet().equals("EMPRESAS")
                && (row.state() == State.VALID || row.state() == State.EXISTING)).findFirst().orElse(null);
        Outcome declarationOutcome = declaration == null || previous == null ? null : previous.outcomes().get(declaration.key());
        boolean alreadyStaged = declarationOutcome == Outcome.STAGED || declarationOutcome == Outcome.APPROVED;
        Organization org = organization(company, scope, lockTargets);
        boolean aliasConflict = false;
        if (alreadyStaged) {
            // Approval assigns an official code. Link the original workbook only through the reviewed RUC.
            var approved = approvedOrganization(batch,company,declaration.data().get("ruc"), lockTargets);
            aliasConflict = org != null && (approved == null ? !Objects.equals(org.taxId(),declaration.data().get("ruc"))
                    : !org.id().equals(approved.id()));
            org = approved;
        }
        String companyError = companyError(org, declaration, aliasConflict, alreadyStaged);
        var plannedBranches = new HashMap<String, Branch>();
        var plannedTrainers = new HashSet<List<String>>();
        var result = new ArrayList<RowPlan>();
        for (var row : rows) {
            if (row.state() != State.VALID) {
                result.add(row);
                continue;
            }
            if (companyError != null) {
                result.add(row.with(State.ERROR, companyError));
                continue;
            }
            if (org == null) {
                result.add(row.with(State.PENDING_APPROVAL, row.sheet().equals("EMPRESAS")
                        ? "Empresa pendiente de afiliación y aprobación explícita."
                        : "El registro espera la aprobación de la empresa."));
                continue;
            }
            if (row.sheet().equals("EMPRESAS")) {
                result.add(row.with(State.EXISTING, "La empresa ya está autorizada; se omitirá la creación.", org.id(), null));
                continue;
            }
            try {
                scope.requireOrganization(org.id());
                UUID branch = branchFor(row, scope, identity, org, plannedBranches, lockTargets);
                var resolved = checkEntity(row.with(State.VALID, null, org.id(), branch), plannedTrainers, lockTargets);
                // Only validated rows can fulfill another row's dependency.
                if (resolved.sheet().equals("SEDES") && resolved.state() == State.VALID) {
                    plannedBranches.put(row.data().get("sede_codigo"), new Branch(branch, "NUEVA"));
                }
                if (resolved.sheet().equals("PERSONAL") && !resolved.state().rejected() && TRAINER_ROLES.contains(row.data().get("rol"))) {
                    plannedTrainers.add(List.of(branch.toString(), normalizedEmail(row.data().get("correo"))));
                }
                result.add(resolved);
            } catch (IllegalArgumentException | AccessDeniedException | com.gymvip.exception.ConflictException error) {
                result.add(row.error(error));
            }
        }
        rejectOverlappingClasses(result);
        return result;
    }

    private record ClassWindow(int index,LocalDateTime start,LocalDateTime end){}
    private void rejectOverlappingClasses(List<RowPlan> rows){
        var groups=new HashMap<String,List<ClassWindow>>();
        for(int i=0;i<rows.size();i++){
            var row=rows.get(i);if(!row.sheet().equals("CLASES")||row.state()!=State.VALID)continue;
            var start=LocalDateTime.parse(row.data().get("inicio"));
            groups.computeIfAbsent(row.organization()+":"+normalizedEmail(row.data().get("entrenador_correo")),ignored->new ArrayList<>()).add(new ClassWindow(i,start,start.plusMinutes(Integer.parseInt(row.data().get("duracion_minutos")))));
        }
        var conflicts=new HashSet<Integer>();
        for(var windows:groups.values()){
            windows.sort(Comparator.comparing(ClassWindow::start).thenComparingInt(ClassWindow::index));ClassWindow longest=null;
            for(var window:windows){if(longest!=null&&window.start().isBefore(longest.end())){conflicts.add(longest.index());conflicts.add(window.index());}if(longest==null||window.end().isAfter(longest.end()))longest=window;}
        }
        for(int index:conflicts)rows.set(index,rows.get(index).error(new com.gymvip.exception.ConflictException("El archivo incluye clases del mismo entrenador con horarios cruzados. Corrige o excluye esas filas y vuelve a validar.")));
    }

    private String companyError(Organization org, RowPlan declaration, boolean aliasConflict, boolean alreadyStaged) {
        if (aliasConflict) return "El código del archivo no coincide con la empresa aprobada.";
        if (org == null) {
            if (declaration == null) return "Empresa no disponible en el ámbito autorizado.";
            if (!alreadyStaged && exists("SELECT count(*) FROM organizations WHERE tax_id=?", declaration.data().get("ruc"))) {
                return "El RUC pertenece a una empresa existente. Usa su código autorizado.";
            }
            return null;
        }
        if (!"ACTIVO".equals(org.status())) return "La empresa no está disponible para la importación.";
        if (declaration != null && org.taxId() != null && !org.taxId().equals(declaration.data().get("ruc"))) {
            return "El código y el RUC no corresponden a la misma empresa.";
        }
        return null;
    }

    private Organization organization(String company, Scope scope, boolean lock) {
        return jdbc.query("SELECT id,tax_id,status FROM organizations WHERE code=? AND (CAST(? AS uuid) IS NULL OR id=?)"
                        + (lock ? " FOR SHARE" : ""),
                (rs, i) -> new Organization(rs.getObject("id", UUID.class), rs.getString("tax_id"), rs.getString("status")),
                company, scope.organizationId(), scope.organizationId()).stream().findFirst().orElse(null);
    }

    private Organization approvedOrganization(UUID batch,String company,String taxId,boolean lock) {
        var stages=jdbc.queryForList("""
                SELECT link_required,company_request_id,contact_email FROM data_import_company_staging
                WHERE batch_id=? AND company_code=? AND tax_id=?
                """+(lock?" FOR SHARE":""),batch,company,taxId);
        if(stages.size()>1) return null;
        UUID request=stages.isEmpty()?null:(UUID)stages.getFirst().get("company_request_id");
        if(request==null && !stages.isEmpty() && Boolean.TRUE.equals(stages.getFirst().get("link_required"))) return null;
        // Rows from older releases can resume via a single approved RUC. An explicit link pins the exact case.
        var matches = jdbc.query("""
                SELECT o.id,o.tax_id,o.status FROM organizations o
                WHERE o.tax_id=? AND EXISTS(SELECT 1 FROM organization_requests r
                    WHERE r.approved_organization_id=o.id AND r.ruc=o.tax_id AND r.legal_accepted
                    AND r.status IN ('APROBADA','INVITACION_ENVIADA','ACTIVADA')
                    AND (CAST(? AS uuid) IS NULL OR (r.id=? AND r.contact_authorized_by IS NOT NULL AND r.status='ACTIVADA'
                         AND LOWER(BTRIM(r.contact_email))=LOWER(BTRIM(CAST(? AS text))))))
                """ + (lock ? " FOR SHARE OF o" : ""),
                (rs, i) -> new Organization(rs.getObject("id", UUID.class), rs.getString("tax_id"), rs.getString("status")),
                taxId,request,request,stages.isEmpty()?null:stages.getFirst().get("contact_email"));
        return matches.size() == 1 ? matches.getFirst() : null;
    }

    private UUID branchFor(RowPlan row, Scope scope, String identity, Organization org, Map<String, Branch> planned, boolean lock) {
        if (!BRANCH_ROWS.contains(row.sheet())) return null;
        String branchCode = row.data().get("sede_codigo");
        var branch = planned.get(branchCode);
        if (branch == null) {
            branch = jdbc.query("SELECT id,status FROM branches WHERE organization_id=? AND code=?"
                            + (lock ? " FOR SHARE" : ""),
                    (rs, i) -> new Branch(rs.getObject("id", UUID.class), rs.getString("status")), org.id(), branchCode)
                    .stream().findFirst().orElse(null);
            if (branch != null) planned.put(branchCode, branch);
        }
        if (branch != null) {
            if (!Set.of("ACTIVO", "NUEVA").contains(branch.status())) throw DataImportPolicy.denied();
            scope.requireBranch(org.id(), branch.id());
            return branch.id();
        }
        if (!row.sheet().equals("SEDES")) {
            throw new IllegalArgumentException("Sede no disponible. Usa una sede autorizada o incluye una fila válida en SEDES.");
        }
        scope.requireCompanyWrite();
        return UUID.nameUUIDFromBytes((identity + ":" + row.company() + ":" + branchCode).getBytes(StandardCharsets.UTF_8));
    }

    private RowPlan checkEntity(RowPlan row, Set<List<String>> requestedTrainers, boolean lock) {
        var d = row.data();
        UUID org = row.organization(), branch = row.branch();
        if (row.sheet().equals("INVENTARIO")) {
            var opening = inventory.find(branch,d.get("codigo_barras"),lock);
            return row.opening(opening.id(),opening.initialized());
        }
        boolean existing = switch (row.sheet()) {
            case "SEDES" -> exists("SELECT count(*) FROM branches WHERE id=? AND organization_id=?", branch, org);
            case "PERSONAL" -> staffExists(org, branch, d.get("correo"), d.get("rol"));
            case "MIEMBROS" -> memberExists(org, branch, d);
            case "PLANES" -> exists("SELECT count(*) FROM plans WHERE organization_id=? AND lower(name)=lower(?)", org, d.get("nombre"));
            case "CLASES" -> exists("SELECT count(*) FROM gym_classes WHERE organization_id=? AND branch_id=? AND title=? AND starts_at=?",
                    org, branch, d.get("titulo"), LocalDateTime.parse(d.get("inicio")));
            case "PERFIL_COMERCIAL" -> commercialExists(org, d);
            default -> throw new IllegalArgumentException("Entidad no soportada.");
        };
        if (existing) return row.with(State.EXISTING, "Ya existe en este ámbito; se omitirá sin modificar.");
        if (row.sheet().equals("CLASES")) {
            String coach = d.get("entrenador_correo");
            var trainer = trainer(org, branch, coach, lock);
            if (trainer != null && "ACTIVO".equals(trainer.get("status"))) {
                var calendar=new OperationalSchedule(jdbc);var start=LocalDateTime.parse(d.get("inicio"));
                calendar.require(calendar.classIssues(org,branch,(UUID)trainer.get("id"),start,start.plusMinutes(Integer.parseInt(d.get("duracion_minutos"))),null));
                return row;
            }
            if (trainer != null && "PENDIENTE_ACTIVACION".equals(trainer.get("status"))
                    || requestedTrainers.contains(List.of(branch.toString(), normalizedEmail(coach)))) {
                return row.with(State.PENDING_TRAINER, "La clase espera que se active un entrenador de esta sede.");
            }
            throw new IllegalArgumentException("El entrenador debe pertenecer a esta sede y estar activo o pendiente de activación.");
        }
        return row;
    }

    private boolean staffExists(UUID org, UUID branch, String email, String role) {
        if (!exists("SELECT count(*) FROM accounts WHERE lower(email)=lower(?)", email)) return false;
        if (exists("""
                SELECT count(*) FROM accounts a WHERE lower(a.email)=lower(?) AND a.organization_id=? AND a.primary_branch_id=?
                  AND a.status IN ('ACTIVO','PENDIENTE_ACTIVACION')
                  AND EXISTS(SELECT 1 FROM account_roles r WHERE r.account_id=a.id AND r.role_id=?)
                """, email, org, branch, role)) return true;
        throw new IllegalArgumentException("Correo no disponible. El importador no modifica ni reasigna cuentas.");
    }

    private boolean memberExists(UUID org, UUID branch, Map<String, String> d) {
        String country = d.get("pais"), type = d.get("tipo_documento"), number = d.get("numero_documento");
        if (!exists("SELECT count(*) FROM documents WHERE country_code=? AND document_type=? AND document_number=?", country, type, number)) {
            return false;
        }
        if (exists("""
                SELECT count(*) FROM documents d JOIN clients c ON c.id=d.client_id JOIN branches b ON b.id=c.branch_id
                WHERE d.country_code=? AND d.document_type=? AND d.document_number=? AND b.organization_id=? AND b.id=?
                """, country, type, number, org, branch)) return true;
        throw new IllegalArgumentException("Documento no disponible. El importador no reasigna fichas.");
    }

    private boolean commercialExists(UUID org, Map<String, String> d) {
        if (exists("SELECT count(*) FROM organization_commercial_profiles WHERE organization_id=?", org)) return true;
        CommercialMediaPolicy.validate(mapper, jdbc, org, d.get("servicios_json"), d.get("fotos_json"), d.get("referencia_ubicacion"));
        if (exists("""
                SELECT count(*) FROM (
                    SELECT 1 FROM organization_commercial_profiles WHERE slug=?
                    UNION ALL SELECT 1 FROM organizations WHERE code=? AND id<>?
                ) conflicts
                """,
                d.get("slug"), d.get("slug"), org)) throw new IllegalArgumentException("La dirección pública ya está en uso.");
        return false;
    }

    Map<String, Object> trainer(UUID org, UUID branch, String email, boolean lock) {
        var rows = jdbc.queryForList("""
                SELECT a.id,CASE WHEN a.status='ACTIVO' AND a.must_change_password THEN 'PENDIENTE_ACTIVACION' ELSE a.status END AS status,
                    trim(concat_ws(' ',a.first_name,a.last_name)) AS name FROM accounts a
                WHERE a.organization_id=? AND a.primary_branch_id=? AND lower(a.email)=lower(?)
                AND EXISTS(SELECT 1 FROM account_roles r WHERE r.account_id=a.id AND r.role_id IN ('ENTRENADOR','ENTRENADOR_JEFE'))
                """ + (lock ? " FOR SHARE OF a" : ""), org, branch, email);
        return rows.size() == 1 ? rows.getFirst() : null;
    }

    boolean exists(String sql, Object... values) {
        return Objects.requireNonNullElse(jdbc.queryForObject(sql, Integer.class, values), 0) > 0;
    }

    private static String normalizedEmail(String value) { return value.toLowerCase(Locale.ROOT); }
}
