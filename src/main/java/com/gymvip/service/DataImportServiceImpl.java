package com.gymvip.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.entity.Account;
import com.gymvip.dto.DataImportDtos.*;
import com.gymvip.service.AuditService;
import com.gymvip.service.DashboardService;
import com.gymvip.service.DataImportFailureAudit;
import com.gymvip.model.DataImportPolicy;
import com.gymvip.validator.DataImportRowValidation;
import com.gymvip.service.DataImportService;
import com.gymvip.service.DataImportTemplateService;
import com.gymvip.service.IncidentService;
import com.gymvip.service.ReportService;
import com.gymvip.service.ClientService;
import com.gymvip.service.MemberAccessService.SecurityEmail;
import com.gymvip.dto.RegisterClientRequest;
import com.gymvip.service.PlanService;
import com.gymvip.dto.CreatePlanRequest;
import com.gymvip.validator.CommercialMediaPolicy;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.B2CExperienceRepository;
import com.gymvip.security.StaffAccessPolicy;
import jakarta.persistence.EntityManager;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;

@Service
public class DataImportServiceImpl implements DataImportService {
    private final JdbcTemplate jdbc;
    private final DataImportTemplateService templates;
    private final AccountRepository accounts;
    private final ClientService clients;
    private final PlanService plans;
    private final B2CExperienceRepository commercial;
    private final AuditService audit;
    private final DataImportFailureAudit failures;
    private final PasswordEncoder passwords;
    private final ObjectMapper mapper;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final String activationUrl;
    private final EntityManager entityManager;
    private static final SecureRandom RANDOM=new SecureRandom();
    private static final ZoneId LIMA=ZoneId.of("America/Lima");

    public DataImportServiceImpl(JdbcTemplate jdbc,DataImportTemplateService templates,AccountRepository accounts,
            ClientService clients,PlanService plans,B2CExperienceRepository commercial,AuditService audit,
            DataImportFailureAudit failures,PasswordEncoder passwords,ObjectMapper mapper,ApplicationEventPublisher events,
            Clock clock,@Value("${MEMBER_ACCESS_ACTIVATION_URL:${app.member-access.activation-url:http://127.0.0.1:5173/activar-cuenta}}") String activationUrl,EntityManager entityManager) {
        this.jdbc=jdbc;this.templates=templates;this.accounts=accounts;this.clients=clients;this.plans=plans;
        this.commercial=commercial;this.audit=audit;this.failures=failures;this.passwords=passwords;this.mapper=mapper;this.events=events;this.clock=clock;this.activationUrl=activationUrl;
        this.entityManager=entityManager;
    }
    private record Organization(UUID id,String code) {}
    private record Branch(UUID id,UUID organizationId,String code) {}
    private record ImportRow(String sheet,int number,Map<String,String> data,UUID organization,UUID branch,boolean existing,boolean staged) {}
    private record Analysis(DataImportPreviewResponse preview,List<ImportRow> rows,Account actor,DataImportPolicy.Scope scope) {}

    @Override @Transactional(readOnly=true)
    public byte[] getTemplate(String type,String email,UUID organizationId,UUID branchId) {
        var actor=StaffAccessPolicy.actor(accounts,email);var scope=DataImportPolicy.scope(actor,organizationId,branchId);validateSelectedScope(scope);
        DataImportTemplateService.TemplateVariant variant;
        try { variant=DataImportTemplateService.TemplateVariant.valueOf(type.toUpperCase(Locale.ROOT)); }
        catch(Exception invalid) { throw new IllegalArgumentException("Plantilla no válida: usa empty, demo o example."); }
        var context=jdbc.queryForList("""
            SELECT o.code AS empresa_codigo,o.name AS empresa,b.code AS sede_codigo,b.name AS sede
            FROM organizations o LEFT JOIN branches b ON b.organization_id=o.id AND b.status='ACTIVO'
            WHERE o.status='ACTIVO' AND (CAST(? AS uuid) IS NULL OR o.id=?)
            AND (CAST(? AS uuid) IS NULL OR b.id=?) ORDER BY o.code,b.code
            """,scope.organizationId(),scope.organizationId(),scope.branchId(),scope.branchId());
        return templates.generateWorkbook(variant,scope,context);
    }
    @Override @Transactional(readOnly=true)
    public DataImportPreviewResponse previewImport(MultipartFile file,String email,UUID org,UUID branch,String decisions) {
        return analyze(file,email,org,branch,decisions).preview();
    }
    private void validateSelectedScope(DataImportPolicy.Scope scope) {
        if(scope.organizationId()!=null && !exists("SELECT count(*) FROM organizations WHERE id=? AND status='ACTIVO'",scope.organizationId())) throw DataImportPolicy.denied();
        if(scope.branchId()!=null && !exists("SELECT count(*) FROM branches WHERE id=? AND organization_id=? AND status='ACTIVO'",scope.branchId(),scope.organizationId())) throw DataImportPolicy.denied();
    }
    private Analysis analyze(MultipartFile file,String email,UUID org,UUID branch,String decisions) {
        var actor=StaffAccessPolicy.actor(accounts,email);var scope=DataImportPolicy.scope(actor,org,branch);validateSelectedScope(scope);
        if(file==null || file.isEmpty() || file.getSize()>5*1024*1024 || file.getOriginalFilename()==null || !file.getOriginalFilename().toLowerCase(Locale.ROOT).endsWith(".xlsx")) throw new IllegalArgumentException("Selecciona un archivo .xlsx de hasta 5 MB.");
        var exclusions=exclusions(decisions);byte[] bytes;
        try { bytes=file.getBytes(); }catch(Exception error){throw new IllegalArgumentException("No se pudo leer el archivo XLSX.");}
        String hash=sha(bytes)+sha((actor.getId()+":"+scope+":"+new TreeSet<>(exclusions)).getBytes(StandardCharsets.UTF_8));
        hash=sha(hash.getBytes(StandardCharsets.UTF_8));
        Map<String,Organization> organizations=new HashMap<>();
        jdbc.query("SELECT id,code FROM organizations WHERE status='ACTIVO' AND (CAST(? AS uuid) IS NULL OR id=?)",rs->{organizations.put(rs.getString("code"),new Organization(rs.getObject("id",UUID.class),rs.getString("code")));},scope.organizationId(),scope.organizationId());
        Map<String,Branch> branches=new HashMap<>();
        jdbc.query("SELECT id,organization_id,code FROM branches WHERE status='ACTIVO' AND (CAST(? AS uuid) IS NULL OR organization_id=?) AND (CAST(? AS uuid) IS NULL OR id=?)",rs->{var b=new Branch(rs.getObject("id",UUID.class),rs.getObject("organization_id",UUID.class),rs.getString("code"));branches.put(b.organizationId()+":"+b.code(),b);},scope.organizationId(),scope.organizationId(),scope.branchId(),scope.branchId());
        var summaries=new ArrayList<SheetSummary>();var previews=new LinkedHashMap<String,List<RowPreview>>();var issues=new ArrayList<String>();var rows=new ArrayList<ImportRow>();var seen=new HashSet<String>();
        int total=0,invalid=0,valid=0,staged=0;
        try(var workbook=new XSSFWorkbook(new java.io.ByteArrayInputStream(bytes))) {
            if(workbook.getNumberOfSheets()>12)throw new IllegalArgumentException("La plantilla admite como máximo 12 hojas.");
            for(int i=0;i<workbook.getNumberOfSheets();i++) {
                var sheet=workbook.getSheetAt(i);String name=sheet.getSheetName();
                if(!name.startsWith("00_")&&!DataImportTemplateService.COLUMNS.containsKey(name))issues.add("Hoja no compatible: "+name+". Descarga la plantilla vigente; no se importará silenciosamente.");
            }
            for(var definition:DataImportTemplateService.COLUMNS.entrySet()) {
                var sheet=workbook.getSheet(definition.getKey());if(sheet==null)continue;
                String name=sheet.getSheetName();var sheetPreviews=new ArrayList<RowPreview>();int count=0,ok=0,bad=0,existingCount=0,newCount=0;
                if(sheet.getLastRowNum()>2000)throw new IllegalArgumentException("El archivo supera 2000 filas por hoja.");
                var header=sheet.getRow(0);boolean headerValid=header!=null&&header.getLastCellNum()==definition.getValue().size();
                for(int column=0;headerValid&&column<definition.getValue().size();column++)headerValid=definition.getValue().get(column).equals(cell(header.getCell(column)));
                if(!headerValid){issues.add("Encabezados inválidos en "+name+". Usa la plantilla vigente sin renombrar columnas.");continue;}
                for(int number=1;number<=sheet.getLastRowNum();number++) {
                    var source=sheet.getRow(number);if(empty(source))continue;
                    if(++total>2000)throw new IllegalArgumentException("El lote supera 2000 filas. Divídelo en archivos más pequeños.");count++;
                    var data=new LinkedHashMap<String,String>();var errors=new ArrayList<String>();
                    for(int column=0;column<definition.getValue().size();column++) {
                        var value=source.getCell(column);
                        if(value!=null&&(value.getCellType()==CellType.FORMULA||value.getCellType()==CellType.ERROR))errors.add("No se admiten fórmulas ni celdas con error.");
                        String text=cell(value);if(text.length()>15000)errors.add("Una celda supera el tamaño permitido.");data.put(definition.getValue().get(column),text);
                    }
                    if(source.getLastCellNum()>definition.getValue().size())errors.add("La fila contiene columnas adicionales no admitidas.");
                    String code=data.getOrDefault("empresa_codigo","");String key=name+":"+(number+1);
                    if(exclusions.contains(key)){sheetPreviews.add(new RowPreview(number+1,code,"EXCLUDED",List.of("Fila excluida de la confirmación."),new LinkedHashMap<>(data)));continue;}
                    UUID targetOrg=null,targetBranch=null;boolean existing=false,pending=false;
                    try {
                        if(!errors.isEmpty())throw new IllegalArgumentException(String.join(" ",errors));
                        DataImportRowValidation.validate(name,data,LocalDate.now(clock.withZone(LIMA)),LocalDateTime.now(clock.withZone(LIMA)),mapper);
                        var organization=organizations.get(code);
                        if(name.equals("EMPRESAS")) {
                            if(!scope.platform())throw DataImportPolicy.denied();
                            if(organization==null){if(scope.organizationId()!=null)throw new IllegalArgumentException("La selección actual limita la importación a una empresa ya aprobada.");pending=true;}
                            else{targetOrg=organization.id();scope.requireOrganization(targetOrg);existing=true;}
                        }else{
                            if(organization==null)throw new IllegalArgumentException("Empresa no disponible o pendiente de aprobación. Apruébala antes de importar sus registros.");
                            targetOrg=organization.id();scope.requireOrganization(targetOrg);
                            if(Set.of("SEDES","PLANES","PERFIL_COMERCIAL").contains(name))scope.requireCompanyWrite();
                            if(Set.of("SEDES","PERSONAL","MIEMBROS","CLASES").contains(name)) {
                                var candidate=branches.get(targetOrg+":"+data.get("sede_codigo"));
                                if(name.equals("SEDES")&&candidate==null){if(scope.branchId()!=null)throw DataImportPolicy.denied();targetBranch=UUID.randomUUID();}
                                else {if(candidate==null)throw new IllegalArgumentException("Sede no disponible: incluye primero una fila válida en SEDES o usa una sede autorizada existente.");targetBranch=candidate.id();scope.requireBranch(targetOrg,targetBranch);if(name.equals("SEDES"))existing=true;}
                            }
                            switch(name) {
                                case "PERSONAL"->{if(!DataImportPolicy.canImportRole(actor,data.get("rol")))throw new IllegalArgumentException("El rol no es delegable en tu ámbito. No se importan administradores de plataforma o empresa.");if(exists("SELECT count(*) FROM accounts WHERE lower(email)=lower(?)",data.get("correo")))throw new IllegalArgumentException("Correo no disponible. El importador no modifica cuentas existentes.");}
                                case "MIEMBROS"->{boolean used=exists("SELECT count(*) FROM documents WHERE country_code=? AND document_type=? AND document_number=?",data.get("pais"),data.get("tipo_documento"),data.get("numero_documento"));if(used){existing=exists("SELECT count(*) FROM documents d JOIN clients c ON c.id=d.client_id JOIN branches b ON b.id=c.branch_id WHERE d.country_code=? AND d.document_type=? AND d.document_number=? AND b.organization_id=? AND b.id=?",data.get("pais"),data.get("tipo_documento"),data.get("numero_documento"),targetOrg,targetBranch);if(!existing)throw new IllegalArgumentException("Documento no disponible. No se reasignan fichas de otra empresa o sede.");}}
                                case "PLANES"->existing=exists("SELECT count(*) FROM plans WHERE organization_id=? AND lower(name)=lower(?)",targetOrg,data.get("nombre"));
                                case "CLASES"->{if(trainer(targetOrg,targetBranch,data.get("entrenador_correo"))==null)throw new IllegalArgumentException("El entrenador debe estar ACTIVO en esa sede. Activa primero su invitación y después importa las clases.");existing=exists("SELECT count(*) FROM gym_classes WHERE organization_id=? AND branch_id=? AND title=? AND starts_at=?",targetOrg,targetBranch,data.get("titulo"),LocalDateTime.parse(data.get("inicio")));}
                                case "PERFIL_COMERCIAL"->{CommercialMediaPolicy.validate(mapper,jdbc,targetOrg,data.get("servicios_json"),data.get("fotos_json"),data.get("referencia_ubicacion"));existing=exists("SELECT count(*) FROM organization_commercial_profiles WHERE organization_id=?",targetOrg);if(!data.get("slug").isEmpty()&&exists("SELECT count(*) FROM organization_commercial_profiles WHERE slug=? AND organization_id<>?",data.get("slug"),targetOrg))throw new IllegalArgumentException("La dirección pública ya está en uso.");}
                                default->{}
                            }
                        }
                        String identity=name+":"+code+":"+switch(name){case "EMPRESAS","PERFIL_COMERCIAL"->code;case "SEDES"->data.get("sede_codigo");case "PERSONAL"->data.get("correo").toLowerCase(Locale.ROOT);case "MIEMBROS"->data.get("pais")+data.get("tipo_documento")+data.get("numero_documento");case "PLANES"->data.get("nombre").toLowerCase(Locale.ROOT);default->data.get("sede_codigo")+data.get("titulo")+data.get("inicio");};
                        if(!seen.add(identity))throw new IllegalArgumentException("Identificador duplicado dentro del archivo.");
                        if(name.equals("SEDES")&&!existing)branches.put(targetOrg+":"+data.get("sede_codigo"),new Branch(targetBranch,targetOrg,data.get("sede_codigo")));
                    }catch(IllegalArgumentException|org.springframework.security.access.AccessDeniedException error){errors.clear();errors.add(error.getMessage());}
                    if(errors.isEmpty()){ok++;valid++;if(existing)existingCount++;else newCount++;if(pending)staged++;rows.add(new ImportRow(name,number+1,data,targetOrg,targetBranch,existing,pending));}
                    else{bad++;invalid++;}
                    sheetPreviews.add(new RowPreview(number+1,code,errors.isEmpty()?(pending?"PENDING_APPROVAL":existing?"EXISTING":"VALID"):"ERROR",errors.isEmpty()?(pending?List.of("Se guardará una solicitud pendiente. No crea ni activa una empresa; requiere afiliación y aprobación."):existing?List.of("Ya existe en tu ámbito; se omitirá sin modificar."):List.of()):List.copyOf(errors),new LinkedHashMap<>(data)));
                }
                summaries.add(new SheetSummary(name,name,count,ok,bad,0,newCount,existingCount));previews.put(name,sheetPreviews);
            }
        }catch(IllegalArgumentException error){throw error;}catch(Exception error){throw new IllegalArgumentException("No se pudo analizar el XLSX. Revisa el formato y usa una plantilla vigente.",error);}
        if(total==0)issues.add("El archivo no contiene filas de datos.");
        var preview=new DataImportPreviewResponse(filename(file),file.getSize(),summaries.size(),total,valid,invalid,summaries,previews,issues,invalid==0&&issues.isEmpty()&&!rows.isEmpty(),hash,staged);
        return new Analysis(preview,rows,actor,scope);
    }
    private Set<String> exclusions(String json) {
        if(json==null||json.isBlank())return Set.of();
        try {List<DataImportDecisionDto> items=mapper.readValue(json,new TypeReference<>(){});if(items.size()>2000)throw new IllegalArgumentException();var result=new HashSet<String>();for(var item:items){if(!"EXCLUDE".equals(item.action())||!DataImportTemplateService.COLUMNS.containsKey(item.sheetName())||item.rowNumber()<2||item.fieldOverrides()!=null&&!item.fieldOverrides().isEmpty())throw new IllegalArgumentException();result.add(item.sheetName()+":"+item.rowNumber());}return result;}
        catch(Exception error){throw new IllegalArgumentException("Decisiones inválidas: solo se admite EXCLUDE sin modificar valores.");}
    }
    @Override @Transactional
    public DataImportResultResponse confirmImport(MultipartFile file,String email,UUID org,UUID branch,String mode,String decisions,String previewHash,boolean sendInvitations) {
        var actor=StaffAccessPolicy.actor(accounts,email);var scope=DataImportPolicy.scope(actor,org,branch);validateSelectedScope(scope);
        var id=UUID.randomUUID();long started=System.nanoTime();String hash="unavailable";
        try {
            if(!"CREATE_ONLY".equals(mode))throw new IllegalArgumentException("Solo se admite CREATE_ONLY. Los registros existentes no se reemplazan.");
            var analysis=analyze(file,email,org,branch,decisions);hash=analysis.preview().previewHash();
            if(!Objects.equals(hash,previewHash))throw new IllegalArgumentException("El archivo, ámbito o exclusiones cambió. Vuelve a validar antes de confirmar.");
            if(!analysis.preview().readyForImport())throw new IllegalArgumentException("Hay errores de filas o dependencias. Corrígelos o exclúyelos y vuelve a validar.");
            if(!sendInvitations&&analysis.rows().stream().anyMatch(row->row.sheet().equals("PERSONAL")&&!row.existing()))throw new IllegalArgumentException("Confirma el envío de invitaciones de activación antes de importar personal.");
            var prior=jdbc.queryForList("SELECT id FROM data_import_batches WHERE actor_id=? AND file_hash=? AND status IN ('SUCCESS','SUCCESS_WITH_PENDING','PENDING_APPROVAL')",actor.getId(),hash);
            if(!prior.isEmpty())throw new IllegalArgumentException("Este lote ya fue confirmado. Consulta el historial; no se duplicarán sus registros.");
            jdbc.update("INSERT INTO data_import_batches(id,actor_id,actor_email,organization_id,branch_id,filename,file_hash,status,summary) VALUES (?,?,?,?,?,?,?,'PROCESSING','Validación completa; transacción en ejecución')",id,actor.getId(),email,scope.organizationId(),scope.branchId(),filename(file),hash);
            int inserted=0,staged=0,skipped=analysis.preview().totalRecords()-analysis.rows().size();var counts=new LinkedHashMap<String,Integer>();
            for(var row:analysis.rows()) {
                if(row.existing()){skipped++;continue;}
                if(row.staged()){var d=row.data();jdbc.update("INSERT INTO data_import_company_staging(id,batch_id,company_code,business_name,tax_id,contact_email) VALUES (?,?,?,?,?,?)",UUID.randomUUID(),id,d.get("empresa_codigo"),d.get("nombre"),d.get("ruc"),d.get("correo_contacto"));staged++;continue;}
                apply(row,email);inserted++;counts.merge(row.sheet(),1,Integer::sum);
            }
            String status=staged>0?(inserted>0?"SUCCESS_WITH_PENDING":"PENDING_APPROVAL"):"SUCCESS";
            String summary=inserted+" registros creados; "+skipped+" omitidos; "+staged+" empresas pendientes de afiliación/aprobación.";
            jdbc.update("UPDATE data_import_batches SET status=?,inserted_count=?,skipped_count=?,staged_count=?,summary=? WHERE id=?",status,inserted,skipped,staged,summary,id);
            audit.recordEvent(email,"DATA_IMPORT_SCOPED","ImportBatch",id.toString(),summary);
            entityManager.flush();
            return new DataImportResultResponse(id.toString(),status,email,LocalDateTime.now(clock).toString(),analysis.preview().totalRecords(),inserted,0,skipped,0,(System.nanoTime()-started)/1000000,counts,List.of(summary,"Personal: activación individual por invitación; fichas de miembros sin consentimiento ni cuenta de app inventados."),null,staged);
        }catch(RuntimeException error){failures.record(UUID.randomUUID(),actor,scope,file==null?"archivo.xlsx":filename(file),hash);throw error;}
    }
    private void apply(ImportRow row,String email) {
        var d=row.data();UUID org=row.organization(),branch=row.branch();
        switch(row.sheet()) {
            case "SEDES"->jdbc.update("INSERT INTO branches(id,organization_id,code,name,city,district,address,phone,capacity,is_published,status) VALUES (?,?,?,?,?,?,?,?,?,false,'ACTIVO')",branch,org,d.get("sede_codigo"),d.get("nombre"),d.get("ciudad"),d.get("distrito"),d.get("direccion"),nullable(d.get("telefono")),Integer.parseInt(d.get("capacidad")));
            case "PERSONAL"->createStaff(d,org,branch);
            case "MIEMBROS"->clients.registerClient(new RegisterClientRequest(d.get("nombres"),d.get("apellidos"),LocalDate.parse(d.get("fecha_nacimiento")),d.get("pais"),d.get("tipo_documento"),d.get("numero_documento"),nullable(d.get("telefono")),nullable(d.get("correo"))),email,branch);
            case "PLANES"->plans.createPlan(new CreatePlanRequest(d.get("nombre"),nullable(d.get("descripcion")),Integer.parseInt(d.get("duracion_dias")),new BigDecimal(d.get("precio_pen")),nullable(d.get("beneficios")),nullable(d.get("condiciones"))),email,org);
            case "CLASES"->{var coach=trainer(org,branch,d.get("entrenador_correo"));if(coach==null)throw new IllegalArgumentException("El entrenador dejó de estar disponible. Vuelve a validar.");jdbc.update("INSERT INTO gym_classes(id,organization_id,branch_id,title,category,trainer_name,trainer_account_id,starts_at,duration_minutes,capacity,status) VALUES (?,?,?,?,?,?,?,?,?,?,'PROGRAMADA')",UUID.randomUUID(),org,branch,d.get("titulo"),d.get("categoria"),coach.get("name"),coach.get("id"),LocalDateTime.parse(d.get("inicio")),Integer.parseInt(d.get("duracion_minutos")),Integer.parseInt(d.get("capacidad")));}
            case "PERFIL_COMERCIAL"->commercial.saveCommercialProfile(email,org,d.get("slug"),d.get("titular"),d.get("frase"),d.get("descripcion"),"[]",d.get("horarios_json"),d.get("fotos_json"),"[]",d.get("whatsapp"),d.get("instagram"),d.get("sitio_web"),"BORRADOR",d.get("servicios_json"),d.get("referencia_ubicacion"));
            default->throw new IllegalArgumentException("Entidad no soportada.");
        }
    }
    private void createStaff(Map<String,String> d,UUID org,UUID branch) {
        UUID id=UUID.randomUUID(),invitation=UUID.randomUUID();String temporary=random(18)+"aA7!",token=random(32);LocalDateTime now=LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC),expires=now.plusHours(24);String email=d.get("correo").toLowerCase(Locale.ROOT);
        jdbc.update("INSERT INTO accounts(id,email,password_hash,status,must_change_password,temporary_password_expires_at,first_name,last_name,phone,organization_id,primary_branch_id) VALUES (?,?,?,'PENDIENTE_ACTIVACION',true,?,?,?,?,?,?)",id,email,passwords.encode(temporary),expires,d.get("nombres"),d.get("apellidos"),nullable(d.get("telefono")),org,branch);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)",id,d.get("rol"));
        jdbc.update("INSERT INTO account_branch_assignments(id,account_id,organization_id,branch_id,branch_role,is_primary,status,assigned_by) VALUES (?,?,?,?,?,true,'ACTIVO','IMPORT')",UUID.randomUUID(),id,org,branch,d.get("rol"));
        jdbc.update("INSERT INTO member_access_invitations(id,account_id,token_hash,expires_at,created_at) VALUES (?,?,?,?,?)",invitation,id,sha(token.getBytes(StandardCharsets.UTF_8)),expires,now);
        events.publishEvent(new SecurityEmail(invitation,email,"Activa tu acceso a GYM VIP","account_activation",Map.of("username",email,"temporaryPassword",temporary,"recipientName",d.get("nombres"),"link",activationUrl+"#token="+token,"expirationHours",24,"idempotencyKey","import-access-"+invitation)));
    }
    private Map<String,Object> trainer(UUID org,UUID branch,String email) {
        var rows=jdbc.queryForList("SELECT a.id,trim(concat_ws(' ',a.first_name,a.last_name)) AS name FROM accounts a WHERE a.organization_id=? AND a.primary_branch_id=? AND lower(a.email)=lower(?) AND a.status='ACTIVO' AND EXISTS(SELECT 1 FROM account_roles r WHERE r.account_id=a.id AND r.role_id IN ('ENTRENADOR','ENTRENADOR_JEFE'))",org,branch,email);return rows.size()==1?rows.getFirst():null;
    }
    @Override @Transactional(readOnly=true)
    public List<ImportHistoryItem> getImportHistory(String email,UUID org,UUID branch) {
        var actor=StaffAccessPolicy.actor(accounts,email);var scope=DataImportPolicy.scope(actor,org,branch);validateSelectedScope(scope);
        return jdbc.query("SELECT id,created_at,actor_email,filename,status,inserted_count,error_count,summary FROM data_import_batches WHERE (CAST(? AS uuid) IS NULL OR organization_id=?) AND (CAST(? AS uuid) IS NULL OR branch_id=?) ORDER BY created_at DESC LIMIT 50",(rs,index)->new ImportHistoryItem(rs.getObject("id").toString(),rs.getTimestamp("created_at").toLocalDateTime().toString(),rs.getString("actor_email"),rs.getString("filename"),rs.getString("status"),rs.getInt("inserted_count"),rs.getInt("error_count"),rs.getString("summary")),scope.organizationId(),scope.organizationId(),scope.branchId(),scope.branchId());
    }
    private boolean exists(String sql,Object...values){return Optional.ofNullable(jdbc.queryForObject(sql,Integer.class,values)).orElse(0)>0;}
    private static String cell(Cell cell){if(cell==null)return "";if(cell.getCellType()==CellType.NUMERIC&&DateUtil.isCellDateFormatted(cell)){var value=cell.getLocalDateTimeCellValue();return value.toLocalTime().equals(LocalTime.MIDNIGHT)?value.toLocalDate().toString():value.toString();}return new DataFormatter(Locale.ROOT).formatCellValue(cell).trim();}
    private static boolean empty(Row row){if(row==null)return true;for(var cell:row)if(!cell(cell).isBlank())return false;return true;}
    private static String nullable(String text){return text==null||text.isBlank()?null:text;}
    private static String filename(MultipartFile file){String value=Objects.toString(file.getOriginalFilename(),"archivo.xlsx").replace('\\','/');value=value.substring(value.lastIndexOf('/')+1).replaceAll("[\\p{Cntrl}]","");return value.substring(0,Math.min(value.length(),180));}
    private static String random(int size){byte[] bytes=new byte[size];RANDOM.nextBytes(bytes);return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);}
    private static String sha(byte[] value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));}catch(Exception error){throw new IllegalStateException(error);}}
}
