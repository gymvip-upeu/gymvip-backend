package com.gymvip.service;

import com.gymvip.integration.ApiPeruDevRucClient;
import com.gymvip.entity.Account;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.security.StaffAccessPolicy;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

@Service
public class CompanyFiscalVerificationService {
    public static final Duration MAX_AGE=Duration.ofHours(24);
    private final JdbcTemplate jdbc;
    private final TenantScopeResolver scope;
    private final CompanyRucLookupService provider;
    private final AuditService audit;
    private final Clock clock;
    private final TransactionTemplate transactions,outsideTransaction;
    private final ConcurrentHashMap<UUID,CompletableFuture<ApiPeruDevRucClient.Lookup>> inFlight=new ConcurrentHashMap<>();

    public CompanyFiscalVerificationService(JdbcTemplate jdbc,TenantScopeResolver scope,CompanyRucLookupService provider,
            AuditService audit,Clock clock,PlatformTransactionManager manager){
        this.jdbc=jdbc;this.scope=scope;this.provider=provider;this.audit=audit;this.clock=clock;
        transactions=new TransactionTemplate(manager);transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        outsideTransaction=new TransactionTemplate(manager);outsideTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }
    public record Review(String fiscalStatus,String fiscalCondition,String verifiedBusinessName,String representativeEvidence,
            boolean contactConfirmed,String fiscalSource,Instant fiscalCheckedAt,String fiscalEvidenceReference) {}
    private Account platformActor(String email){
        Account actor=scope.resolveActorByEmail(email);
        if(!scope.isGlobalPlatformRole(actor)||!"ACTIVO".equals(actor.getStatus())||actor.isMustChangePassword())throw StaffAccessPolicy.denied();
        return actor;
    }
    private Map<String,Object> request(UUID id,boolean lock){
        return jdbc.queryForList("SELECT id,ruc,status,approved_organization_id,business_name,updated_at_utc FROM organization_requests WHERE id=?"+(lock?" FOR UPDATE":""),id)
                .stream().findFirst().orElseThrow(()->new ResourceNotFoundException("Solicitud empresarial no encontrada."));
    }
    private void requireReviewable(Map<String,Object> request){
        if(request.get("approved_organization_id")!=null||!List.of("RECIBIDA","EN_REVISION","OBSERVADA").contains(request.get("status")))
            throw new ConflictException("La solicitud no admite una nueva verificación previa a la aprobación.");
    }
    private void unchanged(Map<String,Object> before,Map<String,Object> after){
        requireReviewable(after);
        if(!Objects.equals(before.get("ruc"),after.get("ruc"))||!Objects.equals(before.get("status"),after.get("status"))
                ||!Objects.equals(before.get("updated_at_utc"),after.get("updated_at_utc")))
            throw new ConflictException("La solicitud cambió durante la consulta. Actualízala antes de continuar.");
    }
    private boolean fresh(Instant checked){return checked!=null&&!checked.isAfter(clock.instant())&&!checked.isBefore(clock.instant().minus(MAX_AGE));}
    private List<ApiPeruDevRucClient.Lookup> cached(UUID request,String ruc){
        return jdbc.query("""
            SELECT ruc,business_name,fiscal_status,fiscal_condition,address,checked_at
            FROM company_fiscal_checks WHERE request_id=? AND ruc=? AND result_code='FOUND' AND source='APIPERUDEV'
            AND checked_at>=? AND checked_at<=? ORDER BY checked_at DESC,id DESC LIMIT 1
            """,(r,n)->new ApiPeruDevRucClient.Lookup(true,"FOUND",false,
                "Consulta fiscal reciente. Revisa representación y contacto antes de aprobar.",r.getString("ruc"),r.getString("business_name"),
                r.getString("fiscal_status"),r.getString("fiscal_condition"),r.getString("address"),r.getTimestamp("checked_at").toInstant()),
                request,ruc,Timestamp.from(clock.instant().minus(MAX_AGE)),Timestamp.from(clock.instant()))
                .stream().filter(result->fresh(result.checkedAt())).toList();
    }
    public ApiPeruDevRucClient.Lookup verify(String email,UUID requestId){
        return outsideTransaction.execute(ignored->verifyOutsideTransaction(email,requestId));
    }
    private ApiPeruDevRucClient.Lookup verifyOutsideTransaction(String email,UUID requestId){
        platformActor(email);var initial=request(requestId,false);requireReviewable(initial);
        String ruc=(String)initial.get("ruc");
        var mine=new CompletableFuture<ApiPeruDevRucClient.Lookup>();var existing=inFlight.putIfAbsent(requestId,mine);
        if(existing!=null){
            ApiPeruDevRucClient.Lookup shared;
            try{shared=existing.join();}catch(CompletionException failure){
                if(failure.getCause() instanceof RuntimeException cause)throw cause;throw new IllegalStateException("Consulta fiscal interrumpida.");
            }
            return transactions.execute(ignored->{
                platformActor(email);var current=request(requestId,true);requireReviewable(current);
                if(!ruc.equals(current.get("ruc")))throw new ConflictException("El RUC cambió durante la consulta. Actualiza la solicitud.");
                return shared.success()?shared.asCached(clock.instant()):shared;
            });
        }
        try{
            var cached=cached(requestId,ruc);
            ApiPeruDevRucClient.Lookup result;
            if(!cached.isEmpty()){
                result=transactions.execute(ignored->{platformActor(email);unchanged(initial,request(requestId,true));
                    audit.recordEvent(email,"VERIFY_COMPANY_RUC_CACHE","OrganizationRequest",requestId.toString(),"FOUND");
                    return cached.getFirst().asCached(clock.instant());});
            }else{
                // Remote work stays outside both the caller transaction and the short write transaction.
                var response=provider.lookup(ruc);
                if(response==null||!ruc.equals(response.ruc())||response.checkedAt()==null||response.checkedAt().isAfter(clock.instant()))
                    response=new ApiPeruDevRucClient.Lookup(false,"PROVIDER_INVALID_RESPONSE",false,"No se obtuvo una respuesta fiscal válida.",ruc,null,null,null,null,clock.instant());
                final var lookup=response;
                result=transactions.execute(ignored->{
                    Account actor=platformActor(email);unchanged(initial,request(requestId,true));
                    insert(UUID.randomUUID(),requestId,ruc,lookup,"APIPERUDEV",actor.getId());
                    if(lookup.success())jdbc.update("""
                        UPDATE organization_requests SET verified_business_name=?,fiscal_status=?,fiscal_condition=?,
                        fiscal_reviewed_at=?,fiscal_reviewed_by=?,updated_at_utc=NOW() WHERE id=?
                        """,lookup.businessName(),lookup.fiscalStatus(),lookup.fiscalCondition(),Timestamp.from(lookup.checkedAt()),email,requestId);
                    audit.recordEvent(email,"VERIFY_COMPANY_RUC","OrganizationRequest",requestId.toString(),lookup.code());return lookup;
                });
            }
            mine.complete(result);return result;
        }catch(RuntimeException|Error failure){mine.completeExceptionally(failure);throw failure;}
        finally{inFlight.remove(requestId,mine);}
    }
    private void insert(UUID check,UUID request,String ruc,ApiPeruDevRucClient.Lookup result,String source,UUID actor){
        jdbc.update("""
            INSERT INTO company_fiscal_checks(id,request_id,ruc,result_code,source,business_name,fiscal_status,
                fiscal_condition,address,checked_at,checked_by) VALUES (?,?,?,?,?,?,?,?,?,?,?)
            """,check,request,ruc,result.code(),source,result.businessName(),result.fiscalStatus(),result.fiscalCondition(),result.address(),Timestamp.from(result.checkedAt()),actor);
    }
    private static String normalized(String value){return value==null?"":value.trim().replaceAll("\\s+"," ").toUpperCase(Locale.ROOT);}
    private boolean matches(ApiPeruDevRucClient.Lookup proof,Review review){
        return fresh(proof.checkedAt())&&normalized(proof.businessName()).equals(normalized(review.verifiedBusinessName()))
                &&("ACTIVO".equals(normalized(proof.fiscalStatus()))?"ACTIVO":"OBSERVADO").equals(review.fiscalStatus())
                &&("HABIDO".equals(normalized(proof.fiscalCondition()))?"HABIDO":"OBSERVADO").equals(review.fiscalCondition());
    }
    @Transactional
    public Map<String,Object> recordReview(String email,UUID requestId,Review review){
        Account actor=platformActor(email);var request=request(requestId,true);requireReviewable(request);
        if(review==null||review.verifiedBusinessName()==null||review.verifiedBusinessName().isBlank()||review.verifiedBusinessName().length()>200
                ||review.representativeEvidence()==null||review.representativeEvidence().isBlank()||review.representativeEvidence().length()>240
                ||review.fiscalStatus()==null||review.fiscalCondition()==null
                ||!List.of("ACTIVO","OBSERVADO").contains(review.fiscalStatus())||!List.of("HABIDO","OBSERVADO").contains(review.fiscalCondition()))
            throw new IllegalArgumentException("Completa los datos fiscales y la evidencia de representación.");
        String ruc=(String)request.get("ruc");
        if(!ApiPeruDevRucClient.validRuc(ruc))throw new IllegalArgumentException("Revisa el RUC y su dígito verificador antes de registrar evidencia.");
        var proofs=cached(requestId,ruc).stream().filter(proof->matches(proof,review)).toList();
        Instant checked;
        if(review.fiscalSource()==null&&review.fiscalCheckedAt()==null&&review.fiscalEvidenceReference()==null&&!proofs.isEmpty())checked=proofs.getFirst().checkedAt();
        else{
            if(review.fiscalSource()==null&&review.fiscalCheckedAt()==null&&review.fiscalEvidenceReference()==null)
                throw new ConflictException("Consulta el RUC o registra fuente SUNAT, fecha y referencia de evidencia fiscal manual.");
            if(!"SUNAT_MANUAL".equals(review.fiscalSource())||!fresh(review.fiscalCheckedAt())||review.fiscalEvidenceReference()==null
                    ||!review.fiscalEvidenceReference().matches("[A-Za-z0-9][A-Za-z0-9._:/# -]{7,239}"))
                throw new IllegalArgumentException("Registra SUNAT_MANUAL, una fecha real de las últimas 24 horas y una referencia de evidencia sin credenciales ni parámetros privados.");
            checked=review.fiscalCheckedAt();UUID check=UUID.randomUUID();
            var manual=new ApiPeruDevRucClient.Lookup(true,"FOUND",false,"Evidencia fiscal manual registrada.",ruc,review.verifiedBusinessName().trim(),review.fiscalStatus(),review.fiscalCondition(),null,checked,false,0,"SUNAT_MANUAL");
            insert(check,requestId,ruc,manual,"SUNAT_MANUAL",actor.getId());
            audit.recordEvent(email,"RECORD_MANUAL_COMPANY_RUC","CompanyFiscalCheck",check.toString(),
                    "{\"source\":\"SUNAT_MANUAL\",\"checkedAt\":\""+checked+"\",\"evidenceReference\":\""+review.fiscalEvidenceReference()+"\",\"requestId\":\""+requestId+"\",\"recordedAt\":\""+clock.instant()+"\"}");
        }
        if(jdbc.update("""
            UPDATE organization_requests SET fiscal_status=?,fiscal_condition=?,verified_business_name=?,
                representative_evidence=?,verified_contact_at=CASE WHEN ? THEN NOW() ELSE NULL END,
                fiscal_reviewed_at=?,fiscal_reviewed_by=?,updated_at_utc=NOW() WHERE id=?
            """,review.fiscalStatus(),review.fiscalCondition(),review.verifiedBusinessName().trim(),review.representativeEvidence().trim(),review.contactConfirmed(),Timestamp.from(checked),email,requestId)!=1)
            throw new ConflictException("La solicitud cambió durante la revisión.");
        audit.recordEvent(email,"REVIEW_COMPANY_IDENTITY","OrganizationRequest",requestId.toString(),"Evidencia fiscal y de representación registradas; contacto según confirmación explícita.");
        var saved=jdbc.queryForMap("SELECT * FROM organization_requests WHERE id=?",requestId);
        var response=new LinkedHashMap<String,Object>();
        saved.forEach((key,value)->{
            StringBuilder camel=new StringBuilder();boolean upper=false;
            for(char c:key.toLowerCase(Locale.ROOT).toCharArray()){
                if(c=='_')upper=true;else{camel.append(upper?Character.toUpperCase(c):c);upper=false;}
            }
            response.put(camel.toString(),value);
        });
        return response;
    }
    @Transactional(readOnly=true)
    public List<Map<String,Object>> history(String email,UUID requestId){
        platformActor(email);request(requestId,false);
        return jdbc.queryForList("""
            SELECT f.id,f.ruc,f.result_code AS "code",f.source,f.business_name AS "businessName",f.fiscal_status AS "fiscalStatus",
                f.fiscal_condition AS "fiscalCondition",f.address,f.checked_at AS "checkedAt",f.checked_by AS "checkedBy",
                (e.details::jsonb)->>'evidenceReference' AS "fiscalEvidenceReference"
            FROM company_fiscal_checks f LEFT JOIN LATERAL
                (SELECT details FROM audit_events WHERE action='RECORD_MANUAL_COMPANY_RUC' AND entity_name='CompanyFiscalCheck'
                    AND entity_id=f.id::text ORDER BY timestamp_utc DESC,id DESC LIMIT 1) e ON true
            WHERE f.request_id=? ORDER BY f.checked_at DESC,f.id DESC LIMIT 100
            """,requestId);
    }
}
