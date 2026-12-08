package com.gymvip.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.dto.CreatePlanRequest;
import com.gymvip.dto.DataImportDtos.*;
import com.gymvip.dto.RegisterClientRequest;
import com.gymvip.entity.Account;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.model.DataImportPolicy;
import com.gymvip.model.DataImportPolicy.Scope;
import com.gymvip.repository.AccountRepository;
import com.gymvip.security.StaffAccessPolicy;
import com.gymvip.service.DataImportServiceBatches.Batch;
import com.gymvip.service.DataImportServiceBatches.Outcome;
import com.gymvip.service.DataImportServiceBatches.Unit;
import com.gymvip.service.DataImportServiceValidation.RowPlan;
import com.gymvip.service.DataImportServiceValidation.State;
import com.gymvip.service.DataImportServiceWorkbook.Upload;
import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

@Service
public class DataImportServiceImpl implements DataImportService {
    private final OperationalSchedule calendar;
    private final JdbcTemplate jdbc;
    private final DataImportTemplateService templates;
    private final AccountRepository accounts;
    private final ClientService clients;
    private final PlanService plans;
    private final SupplementStockService stock;
    private final AuditService audit;
    private final DataImportFailureAudit failures;
    private final PasswordEncoder passwords;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final EntityManager entityManager;
    private final TransactionTemplate transaction;
    private final DataImportServiceBatches batches;
    private final DataImportServiceValidation validation;
    private final com.gymvip.security.TenantScopeResolver tenants;

    private record ActorScope(Account actor, Scope scope) {}
    private record Request(ActorScope access, Upload upload, List<DataImportDecisionDto> decisions, Set<String> exclusions,
                           String identity) {}
    private record Analysis(Map<String, List<RowPlan>> drafts, Map<String, List<RowPlan>> verified, Map<String, Unit> priorUnits,
                            DataImportPreviewResponse preview) {}
    private record Attempt(UUID batchId, UUID lease, Analysis analysis) {}
    private record Totals(String status, int total, int inserted, int skipped, int pending, int errors, String summary) {}

    public DataImportServiceImpl(JdbcTemplate jdbc, DataImportTemplateService templates, AccountRepository accounts,
            ClientService clients, PlanService plans, AuditService audit, DataImportFailureAudit failures,
            PasswordEncoder passwords, ObjectMapper mapper, Clock clock, EntityManager entityManager,
            PlatformTransactionManager transactionManager) {
        this(jdbc,templates,accounts,clients,plans,audit,failures,passwords,mapper,clock,entityManager,transactionManager,null,
                new SupplementStockService(org.springframework.jdbc.core.simple.JdbcClient.create(jdbc),audit,clock));
    }
    @org.springframework.beans.factory.annotation.Autowired
    public DataImportServiceImpl(JdbcTemplate jdbc,DataImportTemplateService templates,AccountRepository accounts,
            ClientService clients,PlanService plans,AuditService audit,DataImportFailureAudit failures,
            PasswordEncoder passwords,ObjectMapper mapper,Clock clock,EntityManager entityManager,
            PlatformTransactionManager transactionManager,com.gymvip.security.TenantScopeResolver tenants,SupplementStockService stock) {
        this.jdbc = jdbc;this.calendar=new OperationalSchedule(jdbc);
        this.templates = templates;
        this.accounts = accounts;
        this.clients = clients;
        this.plans = plans;
        this.stock = stock;
        this.audit = audit;
        this.failures = failures;
        this.passwords = passwords;
        this.mapper = mapper;
        this.clock = clock;
        this.entityManager = entityManager;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.batches = new DataImportServiceBatches(jdbc, mapper);
        this.validation = new DataImportServiceValidation(jdbc, mapper, clock);
        this.tenants=tenants;
    }

    @Override
    @Transactional(readOnly = true)
    public ImportScopes getImportScopes(String email) {
        var access = authorize(email, null, null, null, false);
        Scope scope = access.scope();
        var companies = new LinkedHashMap<UUID, ImportCompany>();
        for (var entry : catalog(scope)) {
            UUID companyId = (UUID) entry.get("organization_id");
            var company = companies.computeIfAbsent(companyId, id -> new ImportCompany(id, (String) entry.get("empresa_codigo"),
                    (String) entry.get("empresa"), new ArrayList<>()));
            if (entry.get("branch_id") instanceof UUID branchId) {
                company.branches().add(new ImportBranch(branchId, (String) entry.get("sede_codigo"), (String) entry.get("sede")));
            }
        }
        List<String> scopes = switch (scope.kind()) {
            case GLOBAL_MULTIEMPRESA -> List.of("GLOBAL_MULTIEMPRESA", "EMPRESA", "SEDE");
            case EMPRESA -> List.of("EMPRESA", "SEDE");
            case SEDE -> List.of("SEDE");
        };
        return new ImportScopes(scope.kind().name(), scopes, List.copyOf(companies.values()));
    }

    @Override
    @Transactional(readOnly = true)
    public byte[] getTemplate(String type, String email, UUID org, UUID branch, String requestedScope, DataImportPolicy.Dataset dataset) {
        var access = authorize(email, org, branch, requestedScope, true);
        DataImportTemplateService.TemplateVariant variant;
        try {
            variant = DataImportTemplateService.TemplateVariant.valueOf(type.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Plantilla no válida: usa empty, demo o example.");
        }
        List<String> roles = StaffAccessPolicy.delegable(access.actor()).stream().map(role -> role.code())
                .filter(role -> DataImportPolicy.canImportRole(access.actor(), role)).sorted().toList();
        boolean inventoryAllowed=DataImportPolicy.inventoryAllowed(access.actor());
        if (dataset==DataImportPolicy.Dataset.INVENTARIO && !inventoryAllowed) throw DataImportPolicy.denied();
        return templates.generateWorkbook(variant, access.scope(), catalog(access.scope()), roles,dataset,inventoryAllowed);
    }

    private List<Map<String, Object>> catalog(Scope scope) {
        return jdbc.queryForList("""
                SELECT o.id AS organization_id,o.code AS empresa_codigo,o.name AS empresa,
                    b.id AS branch_id,b.code AS sede_codigo,b.name AS sede
                FROM organizations o LEFT JOIN branches b ON b.organization_id=o.id AND b.status='ACTIVO'
                WHERE o.status='ACTIVO' AND (CAST(? AS uuid) IS NULL OR o.id=?)
                AND (CAST(? AS uuid) IS NULL OR b.id=?) ORDER BY o.code,b.code
                """, scope.organizationId(), scope.organizationId(), scope.branchId(), scope.branchId());
    }

    @Override
    @Transactional(readOnly = true)
    public DataImportPreviewResponse previewImport(MultipartFile file, String email, UUID org, UUID branch, String decisions,
            String requestedScope) {
        var request = request(authorize(email, org, branch, requestedScope, true), file, decisions);
        return analyze(request, batches.find(request.access().actor().getId(), request.identity())).preview();
    }

    @Override
    @Transactional(readOnly=true)
    public byte[] correctedWorkbook(MultipartFile file,String email,UUID org,UUID branch,String decisions,String previewHash,String requestedScope) {
        var request=request(authorize(email,org,branch,requestedScope,true),file,decisions);
        var analysis=analyze(request,batches.find(request.access().actor().getId(),request.identity()));
        if(previewHash==null || !previewHash.equals(analysis.preview().previewHash()) || !request.upload().issues().isEmpty()) {
            throw new IllegalArgumentException("El contenido, las correcciones o las dependencias cambiaron. Vuelve a validar antes de descargar.");
        }
        var rows=analysis.verified().values().stream().flatMap(Collection::stream)
            .map(row->new DataImportServiceWorkbook.InputRow(row.sheet(),row.input().number(),row.data(),row.input().errors())).toList();
        return DataImportServiceWorkbook.corrected(rows,request.exclusions());
    }

    private ActorScope authorize(String email, UUID org, UUID branch, String requestedScope, boolean checkSelection) {
        Account actor = StaffAccessPolicy.actor(accounts, email);
        boolean platform=actor.getRoles().contains("SUPER_ADMIN");
        UUID own=platform?null:tenants==null?actor.getOrganizationId():tenants.effectiveOrganizationId(actor,null);
        if(!platform&&own==null)throw DataImportPolicy.denied();
        Scope scope = DataImportPolicy.scope(actor, org, branch, requestedScope,own);
        if (checkSelection && scope.organizationId() != null
                && !validation.exists("SELECT count(*) FROM organizations WHERE id=? AND status='ACTIVO'", scope.organizationId())) {
            throw DataImportPolicy.denied();
        }
        if (checkSelection && scope.branchId() != null && !validation.exists(
                "SELECT count(*) FROM branches WHERE id=? AND organization_id=? AND status='ACTIVO'",
                scope.branchId(), scope.organizationId())) throw DataImportPolicy.denied();
        return new ActorScope(actor, scope);
    }

    private Request request(ActorScope access, MultipartFile file, String decisionJson) {
        Upload upload = DataImportServiceWorkbook.read(file);
        List<DataImportDecisionDto> choices = DataImportDecisions.parse(decisionJson, mapper);
        upload = new Upload(upload.filename(),upload.bytes(),DataImportDecisions.apply(upload.rows(),choices),upload.issues());
        var exclusions = new TreeSet<String>();
        for (var choice : choices) {
            String key = choice.sheetName() + ":" + choice.rowNumber();
            if (choice.action().equals("EXCLUDE")) exclusions.add(key);
        }
        String identity = sha("v4|" + sha(upload.bytes()) + "|" + access.actor().getId()
                + "|" + access.scope() + "|" + exclusions);
        // Preserve the v4 key for historical exclusion-only batches. Corrections get a canonical, deterministic key.
        if (DataImportDecisions.hasCorrections(choices)) {
            try { identity=sha("v5|"+identity+"|"+mapper.writeValueAsString(choices)); }
            catch (com.fasterxml.jackson.core.JsonProcessingException invalid) { throw new IllegalArgumentException("No se pudieron validar las correcciones."); }
        }
        return new Request(access, upload, choices, exclusions, identity);
    }

    private Analysis analyze(Request request, Batch prior) {
        var scope = request.access().scope();
        Map<String, Unit> units = prior == null ? Map.of() : batches.units(prior.id());
        var drafts = validation.prepareRows(request.upload().rows(), request.exclusions(), units, scope, request.access().actor());
        var verified = new LinkedHashMap<String, List<RowPlan>>();
        var views = new ArrayList<ImportUnit>();
        for (var item : drafts.entrySet()) {
            Unit previous = units.get(item.getKey());
            var rows = validation.resolve(item.getValue(), previous, scope, request.identity(), prior==null?null:prior.id(), false);
            verified.put(item.getKey(), rows);
            views.add(previewUnit(item.getKey(), rows, previous));
        }
        var rowsBySheet = new LinkedHashMap<String, List<RowPlan>>();
        verified.values().forEach(rows -> rows.forEach(row -> rowsBySheet.computeIfAbsent(row.sheet(), name -> new ArrayList<>()).add(row)));
        var previews = new LinkedHashMap<String, List<RowPreview>>();
        var summaries = new ArrayList<SheetSummary>();
        int valid = 0, invalid = 0, pending = 0;
        for (String sheet : DataImportTemplateService.COLUMNS.keySet()) {
            var rows = rowsBySheet.get(sheet);
            if (rows == null) continue;
            rows.sort(Comparator.comparingInt(row -> row.input().number()));
            int duplicates = count(rows, State.DUPLICATE), errors = count(rows, State.ERROR) + duplicates;
            int validRows = rows.size() - errors - count(rows, State.EXCLUDED);
            int existing = count(rows, State.EXISTING);
            summaries.add(new SheetSummary(sheet, sheet, rows.size(), validRows, errors, duplicates, count(rows, State.VALID), existing));
            previews.put(sheet, rows.stream().map(row -> new RowPreview(row.input().number(), row.input().company(), row.state().name(),
                    row.message() == null ? List.of() : List.of(row.message()), new LinkedHashMap<>(row.data()), diagnostics(row))).toList());
            valid += validRows;
            invalid += errors;
            pending += count(rows, State.PENDING_APPROVAL) + count(rows, State.PENDING_TRAINER);
        }
        boolean actionable = verified.entrySet().stream().anyMatch(e -> actionable(e.getValue(), units.get(e.getKey())));
        boolean ready = request.upload().issues().isEmpty() && actionable && (scope.kind() == DataImportPolicy.Kind.GLOBAL_MULTIEMPRESA || invalid == 0);
        var preview = new DataImportPreviewResponse(request.upload().filename(), request.upload().bytes().length, summaries.size(),
                request.upload().rows().size(), valid, invalid, summaries, previews, request.upload().issues(), ready,
                previewHash(request.identity(), verified, units), pending, scope.kind().name(), prior == null ? null : prior.id().toString(), views);
        return new Analysis(drafts, verified, units, preview);
    }

    private static int count(List<RowPlan> rows, State state) {
        return (int) rows.stream().filter(row -> state == row.state()).count();
    }

    private static List<Diagnostic> diagnostics(RowPlan row) {
        var issues=new ArrayList<Diagnostic>();
        issues.add(row.diagnostic()!=null?row.diagnostic():DataImportDiagnostics.forState(row.state().name(),row.message()));
        if (row.sheet().equals("MIEMBROS") && row.data().get("pais")!=null && !Objects.equals(row.input().data().get("pais"),row.data().get("pais"))) {
            issues.add(new Diagnostic("pais","COUNTRY_NORMALIZED","País normalizado mediante el catálogo ISO reconocido.",row.data().get("pais"),"NONE","Revisar el país canónico; puede guardarse como corrección explícita antes de confirmar."));
        }
        return List.copyOf(issues);
    }

    private static boolean actionable(List<RowPlan> rows, Unit previous) {
        if (rows.stream().anyMatch(row -> row.state().rejected())) return false;
        return rows.stream().anyMatch(row -> row.state() == State.VALID || row.state() == State.EXISTING && !terminal(previous, row)
                || row.sheet().equals("EMPRESAS") && row.state() == State.PENDING_APPROVAL && !staged(previous, row));
    }

    private static boolean terminal(Unit unit, RowPlan row) {
        Outcome outcome = unit == null ? null : unit.outcomes().get(row.key());
        return outcome == Outcome.CREATED || outcome == Outcome.EXISTING || outcome == Outcome.EXCLUDED || outcome == Outcome.APPROVED;
    }

    private static boolean staged(Unit unit, RowPlan row) {
        return unit != null && unit.outcomes().get(row.key()) == Outcome.STAGED;
    }

    private static ImportUnit previewUnit(String company, List<RowPlan> rows, Unit previous) {
        int errors = count(rows, State.ERROR) + count(rows, State.DUPLICATE);
        int pending = count(rows, State.PENDING_APPROVAL) + count(rows, State.PENDING_TRAINER);
        int inserted = previous == null ? 0 : previous.inserted();
        int skipped = count(rows, State.EXCLUDED) + count(rows, State.EXISTING) - inserted;
        String status = errors > 0 ? "DATA_ERRORS" : actionable(rows, previous) ? "READY"
                : unitStatus(inserted, pending, 0, count(rows, State.PENDING_APPROVAL) > 0);
        return new ImportUnit(company, status, rows.size(), inserted, skipped, pending, errors, unitMessage(status));
    }

    private static String previewHash(String identity, Map<String, List<RowPlan>> rows, Map<String, Unit> previous) {
        var source = new StringBuilder(identity);
        rows.forEach((code, group) -> {
            source.append('|').append(code).append(':');
            Unit unit = previous.get(code);
            source.append(unit == null ? 0 : unit.attempts());
            group.forEach(row -> source.append('|').append(fingerprint(row)));
        });
        return sha(source.toString());
    }

    private static String fingerprint(RowPlan row) {
        return row.key() + ":" + row.state() + ":" + row.organization() + ":" + row.branch()
                + (row.supplement()==null ? "" : ":" + row.supplement());
    }

    @Override
    public DataImportResultResponse confirmImport(MultipartFile file, String email, UUID org, UUID branch, String mode,
            String decisions, String previewHash, boolean sendInvitations, String requestedScope) {
        long start = System.nanoTime();
        var access = transaction.execute(tx -> authorize(email, org, branch, requestedScope, true));
        Request request;
        Attempt attempt;
        try {
            if (!"CREATE_ONLY".equals(mode)) throw new IllegalArgumentException("La importación solo admite CREATE_ONLY.");
            request = request(access, file, decisions);
            attempt = transaction.execute(tx -> reserve(request, previewHash));
        } catch (IllegalArgumentException invalid) {
            failures.record(UUID.randomUUID(), access.actor(), access.scope(), DataImportServiceWorkbook.filename(file), "unavailable");
            throw invalid;
        }
        if (attempt.lease() != null) {
            for (var group : attempt.analysis().verified().entrySet()) {
                String company = group.getKey();
                var prior = attempt.analysis().priorUnits().get(company);
                if (prior != null && "SUCCESS".equals(prior.status())) continue;
                try {
                    transaction.executeWithoutResult(tx -> processUnit(request, attempt, company, group.getValue(), prior));
                } catch (RuntimeException failure) {
                    transaction.executeWithoutResult(tx -> failUnit(request, attempt, company, group.getValue(), prior));
                }
            }
            transaction.executeWithoutResult(tx -> {
                batches.renew(attempt.batchId(), attempt.lease());
                batches.finish(attempt.batchId(), attempt.lease(), previewHash);
            });
        }
        return transaction.execute(tx -> result(request, attempt.batchId(), start));
    }

    private Attempt reserve(Request request, String verifiedHash) {
        batches.lock("data-import-batch:" + request.identity());
        Scope scope = request.access().scope();
        Account actor = authorize(request.access().actor().getEmail(), scope.organizationId(), scope.branchId(), scope.kind().name(), true).actor();
        if (!actor.getId().equals(request.access().actor().getId())) throw DataImportPolicy.denied();
        Batch old = batches.find(actor.getId(), request.identity(), true);
        if (old != null && old.lastPreviewHash() != null && old.lastPreviewHash().equals(verifiedHash)) {
            return new Attempt(old.id(), null, null);
        }
        if (old != null && old.claimed()) throw new ConflictException("Hay una confirmación en curso para este lote.");
        var current = analyze(request, old);
        if (!current.preview().previewHash().equals(verifiedHash)) {
            throw new IllegalArgumentException("El contenido, el alcance, las exclusiones o las dependencias cambiaron. Vuelve a validar.");
        }
        if (!current.preview().readyForImport()) {
            throw new IllegalArgumentException("No hay una unidad lista para confirmar. Corrige las filas o espera sus dependencias.");
        }
        UUID batchId = old == null ? UUID.randomUUID() : old.id();
        if (old == null) {
            var rowCounts = new LinkedHashMap<String, Integer>();
            current.verified().forEach((key, group) -> rowCounts.put(key, group.size()));
            batches.create(batchId, actor, scope, scope.kind().name(), request.upload().filename(), request.identity(),
                    request.decisions(), rowCounts);
        }
        UUID lease = UUID.randomUUID();
        if (!batches.claim(batchId, lease)) throw new ConflictException("Hay una confirmación en curso para este lote.");
        return new Attempt(batchId, lease, current);
    }

    private void processUnit(Request request, Attempt attempt, String company, List<RowPlan> expected, Unit prior) {
        if(expected.stream().anyMatch(row->row.sheet().equals("CLASES")&&row.state()==State.VALID)){
            UUID organization=expected.stream().filter(row->row.sheet().equals("CLASES")&&row.state()==State.VALID).map(RowPlan::organization).filter(Objects::nonNull).findFirst().orElseThrow(()->new ConflictException("Selecciona la empresa real de las clases antes de importar."));
            calendar.lockOrganization(organization);
        }
        batches.renew(attempt.batchId(), attempt.lease());
        var scope = request.access().scope();
        var current = authorize(request.access().actor().getEmail(), scope.organizationId(), scope.branchId(), scope.kind().name(), true);
        if (!current.actor().getId().equals(request.access().actor().getId())) throw DataImportPolicy.denied();
        UUID target = expected.stream().map(RowPlan::organization).filter(Objects::nonNull).findFirst().orElse(null);
        batches.lock("data-import-company:" + (target == null ? company : target.toString()));
        if (expected.stream().anyMatch(row -> row.state().rejected())) {
            saveUnit(attempt.batchId(), request.access().actor().getEmail(), rejectedUnit(company, expected, prior, "FAILED"));
            return;
        }
        List<RowPlan> rows = validation.resolve(attempt.analysis().drafts().get(company), prior, current.scope(), request.identity(), attempt.batchId(), true);
        if (!rows.stream().map(DataImportServiceImpl::fingerprint).toList().equals(expected.stream().map(DataImportServiceImpl::fingerprint).toList())) {
            throw new ConflictException("Las dependencias de la empresa cambiaron; vuelve a validar.");
        }
        var outcomes = outcomes(prior);
        int pending = 0;
        boolean pendingApproval = false;
        for (var row : rows) {
            if (terminal(prior, row)) continue;
            switch (row.state()) {
                case EXCLUDED -> outcomes.put(row.key(), Outcome.EXCLUDED);
                case EXISTING -> {
                    if (staged(prior, row)) {
                        jdbc.update("UPDATE data_import_company_staging SET status='APROBADA_VINCULADA' WHERE batch_id=? AND company_code=? AND tax_id=?",
                                attempt.batchId(), company, row.data().get("ruc"));
                    }
                    // Retain the reviewed RUC link for subsequent resumes after staff activation.
                    outcomes.put(row.key(), row.sheet().equals("EMPRESAS") && staged(prior, row)
                            ? Outcome.APPROVED : Outcome.EXISTING);
                }
                case PENDING_APPROVAL -> {
                    if (row.sheet().equals("EMPRESAS") && !staged(prior, row)) {
                        stage(attempt.batchId(), company, row.data());
                        outcomes.put(row.key(), Outcome.STAGED);
                    }
                    pending++;
                    pendingApproval = true;
                }
                case PENDING_TRAINER -> pending++;
                case VALID -> {
                    if (row.sheet().equals("PERSONAL") && !DataImportPolicy.canImportRole(current.actor(), row.data().get("rol"))) {
                        throw DataImportPolicy.denied();
                    }
                    if (row.sheet().equals("INVENTARIO") && !DataImportPolicy.inventoryAllowed(current.actor())) throw DataImportPolicy.denied();
                    apply(row, current.actor().getEmail());
                    outcomes.put(row.key(), Outcome.CREATED);
                }
                default -> throw new IllegalStateException("Una fila rechazada no se puede ejecutar.");
            }
        }
        int inserted = (int) outcomes.values().stream().filter(Outcome.CREATED::equals).count();
        entityManager.flush();
        saveUnit(attempt.batchId(), current.actor().getEmail(),
                new Unit(company, unitStatus(inserted, pending, 0, pendingApproval), rows.size(), pending, 0, attempts(prior), outcomes));
    }

    private void failUnit(Request request, Attempt attempt, String company, List<RowPlan> expected, Unit prior) {
        batches.renew(attempt.batchId(), attempt.lease());
        saveUnit(attempt.batchId(), request.access().actor().getEmail(), rejectedUnit(company, expected, prior, "FAILED"));
    }

    private static Unit rejectedUnit(String company, List<RowPlan> rows, Unit prior, String status) {
        var outcomes = outcomes(prior);
        rows.stream().filter(row -> row.state() == State.EXCLUDED).forEach(row -> outcomes.put(row.key(), Outcome.EXCLUDED));
        int pending = (int) outcomes.values().stream().filter(Outcome.STAGED::equals).count();
        return new Unit(company, status, rows.size(), pending, rows.size() - outcomes.size(), attempts(prior), outcomes);
    }

    private static int attempts(Unit unit) { return unit == null ? 1 : unit.attempts() + 1; }

    private static Map<String, Outcome> outcomes(Unit unit) {
        return unit == null ? new LinkedHashMap<>() : new LinkedHashMap<>(unit.outcomes());
    }

    private void saveUnit(UUID id, String email, Unit unit) {
        batches.save(id, unit);
        var total = totals(batches.units(id).values());
        batches.refresh(id, total.status(), total.inserted(), total.skipped(), total.pending(), total.errors(), total.summary());
        audit.recordEvent(email, "DATA_IMPORT_UNIT", "ImportBatch", id.toString(),
                unit.status() + ": " + unit.inserted() + " creados, " + unit.skipped() + " omitidos, "
                        + unit.pending() + " pendientes, " + unit.errors() + " rechazados.");
    }

    private void stage(UUID id, String company, Map<String, String> data) {
        String taxId = data.get("ruc");
        batches.lock("data-import-tax:" + taxId);
        var requests = jdbc.queryForList("SELECT batch_id,company_code,tax_id FROM data_import_company_staging WHERE company_code=? OR tax_id=?",
                company, taxId);
        if (requests.stream().anyMatch(row -> !company.equals(row.get("company_code")) || !taxId.equals(row.get("tax_id")))) {
            throw new ConflictException("Existe una solicitud con un código o RUC distinto.");
        }
        if (requests.stream().anyMatch(row -> id.equals(row.get("batch_id")))) return;
        jdbc.update("""
                INSERT INTO data_import_company_staging(id,batch_id,company_code,business_name,tax_id,contact_email)
                VALUES (?,?,?,?,?,?)
                """, UUID.randomUUID(), id, company, data.get("nombre"), taxId, data.get("correo_contacto"));
    }

    private void apply(RowPlan row, String email) {
        var d = row.data();
        UUID org = row.organization(), branch = row.branch();
        switch (row.sheet()) {
            case "SEDES" -> jdbc.update("""
                    INSERT INTO branches(id,organization_id,code,name,city,district,address,phone,capacity,is_published,status)
                    VALUES (?,?,?,?,?,?,?,?,?,false,'ACTIVO')
                    """, branch, org, d.get("sede_codigo"), d.get("nombre"), d.get("ciudad"), d.get("distrito"), d.get("direccion"),
                    nullable(d.get("telefono")), Integer.parseInt(d.get("capacidad")));
            case "INVENTARIO" -> stock.recordOpening(branch,row.supplement(),Integer.parseInt(d.get("cantidad_inicial")),email);
            case "PERSONAL" -> createStaff(d, org, branch);
            case "MIEMBROS" -> clients.registerClient(new RegisterClientRequest(d.get("nombres"), d.get("apellidos"),
                    LocalDate.parse(d.get("fecha_nacimiento")), d.get("pais"), d.get("tipo_documento"), d.get("numero_documento"),
                    nullable(d.get("telefono")), nullable(d.get("correo"))), email, branch);
            case "PLANES" -> plans.createPlan(new CreatePlanRequest(d.get("nombre"), nullable(d.get("descripcion")),
                    Integer.parseInt(d.get("duracion_dias")), new BigDecimal(d.get("precio_pen")), nullable(d.get("beneficios")),
                    nullable(d.get("condiciones"))), email, org);
            case "CLASES" -> {
                var coach = validation.trainer(org, branch, d.get("entrenador_correo"), true);
                if (coach == null || !"ACTIVO".equals(coach.get("status"))) {
                    throw new ConflictException("El entrenador dejó de estar disponible.");
                }
                var start=LocalDateTime.parse(d.get("inicio"));
                calendar.require(calendar.classIssues(org,branch,(UUID)coach.get("id"),start,start.plusMinutes(Integer.parseInt(d.get("duracion_minutos"))),null));
                jdbc.update("""
                        INSERT INTO gym_classes(id,organization_id,branch_id,title,category,trainer_name,trainer_account_id,
                            starts_at,duration_minutes,capacity,status)
                        VALUES (?,?,?,?,?,?,?,?,?,?,'PROGRAMADA')
                        """, UUID.randomUUID(), org, branch, d.get("titulo"), d.get("categoria"), coach.get("name"),
                        coach.get("id"), LocalDateTime.parse(d.get("inicio")), Integer.parseInt(d.get("duracion_minutos")),
                        Integer.parseInt(d.get("capacidad")));
            }
            case "PERFIL_COMERCIAL" -> jdbc.update("""
                    INSERT INTO organization_commercial_profiles(organization_id,slug,headline,tagline,about_text,schedule_json,
                        gallery_urls_json,contact_whatsapp,instagram_handle,website_url,publish_status,services_json,location_reference,updated_by)
                    VALUES (?,?,?,?,?,?,?,?,?,?,'BORRADOR',?,?,?)
                    """, org, d.get("slug"), d.get("titular"), d.get("frase"), d.get("descripcion"), d.get("horarios_json"),
                    d.get("fotos_json"), nullable(d.get("whatsapp")), nullable(d.get("instagram")), nullable(d.get("sitio_web")),
                    d.get("servicios_json"), d.get("referencia_ubicacion"), email);
            default -> throw new IllegalArgumentException("Entidad no soportada.");
        }
    }

    private void createStaff(Map<String, String> d, UUID org, UUID branch) {
        UUID id = UUID.randomUUID();
        String email = d.get("correo").toLowerCase(Locale.ROOT);
        String unusablePassword = passwords.encode(UUID.randomUUID().toString());
        jdbc.update("""
                INSERT INTO accounts(id,email,password_hash,status,must_change_password,first_name,last_name,phone,organization_id,primary_branch_id)
                VALUES (?,?,?,'PENDIENTE_ACTIVACION',true,?,?,?,?,?)
                """, id, email, unusablePassword, d.get("nombres"), d.get("apellidos"), nullable(d.get("telefono")), org, branch);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)", id, d.get("rol"));
        jdbc.update("""
                INSERT INTO account_branch_assignments(id,account_id,organization_id,branch_id,branch_role,is_primary,status,assigned_by)
                VALUES (?,?,?,?,?,true,'ACTIVO','IMPORT')
                """, UUID.randomUUID(), id, org, branch, d.get("rol"));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ImportHistoryItem> getImportHistory(String email, UUID org, UUID branch, String requestedScope) {
        var scope = authorize(email, org, branch, requestedScope, true).scope();
        return batches.history(scope).stream().map(batch -> new ImportHistoryItem(batch.id().toString(), batch.timestamp(),
                batch.actor(), batch.filename(), batch.status(), batch.inserted(), batch.errors(), batch.summary(), scope.kind().name(),
                batch.pending())).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ImportHistoryDetail getImportHistoryDetail(String email, UUID org, UUID branch, String requestedScope, UUID batchId) {
        var access = authorize(email, org, branch, requestedScope, true);
        Batch batch = getBatch(access.scope(), batchId);
        var units = dtoUnits(batches.units(batchId).values());
        boolean resumable = !"SUCCESS".equals(batch.status()) && !units.isEmpty() && batch.actorId().equals(access.actor().getId());
        return new ImportHistoryDetail(batchId.toString(), batch.timestamp(), batch.actor(), batch.filename(), batch.status(),
                batch.inserted(), batch.errors(), batch.summary(), access.scope().kind().name(), batch.pending(), resumable, units, batch.decisions());
    }

    private Batch getBatch(Scope scope, UUID id) {
        Batch batch = batches.detail(scope, id);
        if (batch == null) throw new ResourceNotFoundException("Lote no disponible en el ámbito autorizado.");
        return batch;
    }

    private DataImportResultResponse result(Request request, UUID batchId, long start) {
        Scope scope = request.access().scope();
        Batch batch = getBatch(scope, batchId);
        var businessUnits = batches.units(batchId).values();
        var total = totals(businessUnits);
        var insertedByEntity = new TreeMap<String, Integer>();
        businessUnits.forEach(unit -> unit.outcomes().forEach((key, outcome) -> {
            if (outcome == Outcome.CREATED) insertedByEntity.merge(key.substring(0, key.indexOf(':')), 1, Integer::sum);
        }));
        return new DataImportResultResponse(batchId.toString(), total.status(), batch.actor(), batch.timestamp(), total.total(),
                total.inserted(), 0, total.skipped(), total.errors(), (System.nanoTime() - start) / 1_000_000,
                insertedByEntity, List.of(total.summary(), "Las cuentas de personal quedan pendientes para gestionar su acceso individualmente."),
                null, total.pending(), scope.kind().name(), dtoUnits(businessUnits));
    }

    private static List<ImportUnit> dtoUnits(Collection<Unit> businessUnits) {
        return businessUnits.stream().map(unit -> new ImportUnit(unit.company(), unit.status(), unit.total(), unit.inserted(),
                unit.skipped(), unit.pending(), unit.errors(), unitMessage(unit.status()))).toList();
    }

    private static Totals totals(Collection<Unit> units) {
        int total = 0, inserted = 0, skipped = 0, errors = 0, pending = 0;
        boolean approval = false, unfinished = false, successful = false, failed = false;
        for (Unit unit : units) {
            total += unit.total();
            inserted += unit.inserted();
            skipped += unit.skipped();
            errors += unit.errors();
            pending += unit.pending();
            approval |= "PENDING_APPROVAL".equals(unit.status());
            unfinished |= "QUEUED".equals(unit.status());
            failed |= "FAILED".equals(unit.status());
            successful |= !"FAILED".equals(unit.status()) && !"QUEUED".equals(unit.status());
        }
        String status = unfinished ? "PROCESSING" : failed ? (successful || inserted > 0 ? "PARTIAL" : "FAILED")
                : unitStatus(inserted, pending, errors, approval);
        String summary = inserted + " registros creados; " + skipped + " omitidos; " + pending + " pendientes; " + errors + " rechazados.";
        return new Totals(status, total, inserted, skipped, pending, errors, summary);
    }

    private static String unitStatus(int inserted, int pending, int errors, boolean approval) {
        if (errors > 0) return "FAILED";
        if (pending == 0) return "SUCCESS";
        if (inserted > 0) return "SUCCESS_WITH_PENDING";
        return approval ? "PENDING_APPROVAL" : "PENDING_TRAINER";
    }

    private static String unitMessage(String status) {
        return switch (status) {
            case "DATA_ERRORS" -> "Hay errores de datos en esta empresa. Las dependencias pendientes se muestran por separado en sus filas.";
            case "FAILED" -> "Unidad rechazada o revertida. Revisa esta empresa y vuelve a validar.";
            case "PENDING_APPROVAL" -> "Falta la aprobación de la empresa mediante afiliación.";
            case "PENDING_TRAINER" -> "Falta la activación de un entrenador de esta sede.";
            case "SUCCESS_WITH_PENDING" -> "Hay filas aplicadas y dependencias pendientes.";
            case "QUEUED" -> "Unidad por procesar.";
            default -> null;
        };
    }

    private static String nullable(String value) { return value == null || value.isBlank() ? null : value; }
    private static String sha(String value) { return sha(value.getBytes(StandardCharsets.UTF_8)); }
    private static String sha(byte[] value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value)); }
        catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }
}
