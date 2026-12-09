package com.gymvip.service;

import com.gymvip.dto.MembershipAccessCandidateDto;
import com.gymvip.exception.ConflictException;
import com.gymvip.model.PlanAccessTerms;
import com.gymvip.repository.MembershipAccessRepository;
import com.gymvip.repository.MembershipAccessRepository.*;
import com.gymvip.security.TenantScopeResolver;
import com.gymvip.security.StaffAccessPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

@Service
public class MembershipAccessService {
    private static final Set<String> READ_ROLES=Set.of("SUPER_ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION","CAJERO","AUDITOR_EMPRESA");
    private static final Set<String> WRITE_ROLES=Set.of("SUPER_ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION","CAJERO");
    public record Summary(UUID clientId,LocalDate asOfDate,Student student,List<Period> periods,List<Period> beneficiaryPeriods,List<FamilyMember> familyMembers) { }
    private final MembershipAccessRepository records;
    private final TenantScopeResolver scopes;
    private final AuditService audit;
    private final Clock clock;
    public MembershipAccessService(MembershipAccessRepository records,TenantScopeResolver scopes,AuditService audit,Clock clock) {
        this.records=records;this.scopes=scopes;this.audit=audit;this.clock=clock;
    }
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Summary summary(Authentication auth,UUID organization,UUID branch,UUID clientId) {
        authorize(auth,organization,branch,clientId);
        return summary(clientId);
    }
    private Summary summary(UUID clientId) {
        return new Summary(clientId,today(),records.currentStudent(clientId).orElse(null),records.periods(clientId),records.beneficiaryPeriods(clientId),records.family(clientId));
    }
    @Transactional(readOnly=true)
    public List<MembershipAccessCandidateDto> candidates(Authentication auth,UUID organization,UUID branch,UUID holderId,String query) {
        requireWriter(auth);Client holder=authorize(auth,organization,branch,holderId);
        if(query==null || query.trim().length()<2 || query.trim().length()>80) throw new IllegalArgumentException("Busca por nombre o código con 2 a 80 caracteres.");
        return records.familyCandidates(holderId,holder.branchId(),query.trim()).stream()
                .map(candidate -> new MembershipAccessCandidateDto(candidate.id(),candidate.name(),candidate.code()))
                .toList();
    }

    @Transactional
    public Summary verifyStudent(Authentication auth,UUID organization,UUID branch,UUID clientId,UUID requestId,
                                 UUID expectedVerification,String institution,String evidenceReference,LocalDate from,LocalDate until) {
        requireWriter(auth);authorize(auth,organization,branch,clientId); records.lockClients(clientId);authorize(auth,organization,branch,clientId);
        if (!"ACTIVO".equals(records.client(clientId).status())) throw new ConflictException("Activa la ficha del socio antes de registrar su acreditación.");
        if (institution==null || institution.isBlank() || institution.trim().length()>160 || evidenceReference==null || evidenceReference.isBlank()
                || evidenceReference.trim().length()>200 || from==null || until==null || until.isBefore(from) || until.isBefore(today()) || requestId==null) {
            throw new IllegalArgumentException("Revisa institución, referencia de evidencia y fechas de la acreditación.");
        }
        institution=institution.trim(); evidenceReference=evidenceReference.trim();
        var replay=records.studentRequest(requestId).orElse(null);
        if (replay!=null) {
            if (!clientId.equals(replay.clientId()) || !institution.equals(replay.institution()) || !evidenceReference.equals(replay.evidenceReference())
                    || !from.equals(replay.validFrom()) || !until.equals(replay.validUntil()) || replay.revokedAt()!=null) {
                throw new ConflictException("La referencia de operación ya corresponde a otra acreditación. Consulta el estado actual.");
            }
            return summary(clientId);
        }
        var current=records.currentStudent(clientId).orElse(null);
        if (!Objects.equals(expectedVerification,current==null?null:current.id())) throw new ConflictException("La acreditación cambió. Consulta su versión actual.");
        if(records.studentPeriodWouldLoseCoverage(clientId,today(),from,until)) throw new ConflictException("La nueva acreditación debe cubrir los períodos estudiantiles ya pagados. Para retirar una acreditación usa la revocación explícita.");
        UUID actor=scopes.resolveActor(auth).getId();
        if(current!=null) records.revokeStudent(clientId,current.id(),actor,"Sustituida por nueva acreditación verificada.");
        var saved=records.recordStudent(clientId,requestId,institution,evidenceReference,from,until,actor);
        audit.recordEvent(auth.getName(),"VERIFY_STUDENT","StudentVerification",saved.id().toString(),"Socio="+clientId+"; vigencia="+from+"/"+until);
        return summary(clientId);
    }

    @Transactional
    public Summary revokeStudent(Authentication auth,UUID organization,UUID branch,UUID clientId,UUID verification,String reason) {
        requireWriter(auth);authorize(auth,organization,branch,clientId); records.lockClients(clientId);authorize(auth,organization,branch,clientId);
        if(reason==null || reason.trim().length()<5 || reason.trim().length()>300) throw new IllegalArgumentException("Indica un motivo de 5 a 300 caracteres.");
        var current=records.currentStudent(clientId).orElseThrow(()->new ConflictException("No hay una acreditación activa. Actualiza el estado."));
        if(!current.id().equals(verification)) throw new ConflictException("La acreditación cambió. Actualiza el estado.");
        records.revokeStudent(clientId,verification,scopes.resolveActor(auth).getId(),reason.trim());
        audit.recordEvent(auth.getName(),"REVOKE_STUDENT","StudentVerification",verification.toString(),"Socio="+clientId);
        return summary(clientId);
    }

    @Transactional
    public Summary assignFamily(Authentication auth,UUID organization,UUID branch,UUID holderId,UUID periodId,UUID beneficiary,
                                String relationship,boolean consent,long expectedRevision) {
        requireWriter(auth);Client holder=authorize(auth,organization,branch,holderId);
        if(beneficiary==null || holderId.equals(beneficiary) || !consent || !Set.of("PAREJA","HIJO_A","PADRE_MADRE","OTRO").contains(relationship==null?"":relationship)) {
            throw new IllegalArgumentException("Selecciona un beneficiario distinto del titular, relación y consentimiento confirmado.");
        }
        authorize(auth,organization,branch,beneficiary);
        records.lockClients(holderId,beneficiary);
        holder=authorize(auth,organization,branch,holderId);Client member=authorize(auth,organization,branch,beneficiary);
        if(!holder.organizationId().equals(member.organizationId()) || !holder.branchId().equals(member.branchId())
                || !"ACTIVO".equals(holder.status()) || !"ACTIVO".equals(member.status())) throw StaffAccessPolicy.denied();
        Period period=familyPeriod(holderId,periodId,expectedRevision);
        var registered=records.familyPeriod(holderId,periodId);
        boolean known=registered.stream().anyMatch(person->person.clientId().equals(beneficiary));
        if(!known && registered.size()+1>=period.accessTerms().maxMembers()) throw new ConflictException("El período alcanzó su límite de personas distintas, incluido titular. Las plazas no se transfieren a otra persona.");
        if(records.hasOverlappingAccess(beneficiary,periodId,period.startDate(),period.endExclusive())) throw new ConflictException("El beneficiario ya tiene cobertura en un período que se solapa.");
        records.addFamily(periodId,beneficiary,relationship,scopes.resolveActor(auth).getId());
        audit.recordEvent(auth.getName(),"ASSIGN_FAMILY_MEMBER","MembershipPeriod",periodId.toString(),"Beneficiario="+beneficiary+"; revisión="+(expectedRevision+1));
        return summary(holderId);
    }

    @Transactional
    public Summary revokeFamily(Authentication auth,UUID organization,UUID branch,UUID holderId,UUID periodId,UUID beneficiary,long expectedRevision) {
        requireWriter(auth);authorize(auth,organization,branch,holderId);authorize(auth,organization,branch,beneficiary);
        records.lockClients(holderId,beneficiary);authorize(auth,organization,branch,holderId);authorize(auth,organization,branch,beneficiary);
        familyPeriod(holderId,periodId,expectedRevision);
        if(!records.revokeFamily(periodId,beneficiary,scopes.resolveActor(auth).getId())) throw new ConflictException("El beneficiario ya no está activo. Actualiza el listado.");
        audit.recordEvent(auth.getName(),"REVOKE_FAMILY_MEMBER","MembershipPeriod",periodId.toString(),"Beneficiario="+beneficiary+"; revisión="+(expectedRevision+1));
        return summary(holderId);
    }

    private Period familyPeriod(UUID holder,UUID id,long expectedRevision) {
        Period period=records.period(holder,id,true);
        if(expectedRevision<0 || expectedRevision==Long.MAX_VALUE || period.familyRevision()!=expectedRevision) throw new ConflictException("La lista familiar cambió. Actualiza antes de guardar.");
        if(period.accessTerms().mode()!=PlanAccessTerms.Mode.FAMILY || !period.paid() || period.cancelled() || !period.endExclusive().isAfter(today())) {
            throw new ConflictException("Selecciona un período familiar pagado, no cancelado y aún vigente o por comenzar.");
        }
        return period;
    }
    private Client authorize(Authentication auth,UUID organization,UUID branch,UUID clientId) {
        var actor=scopes.resolveActor(auth);
        if(actor.getRoles()==null || actor.getRoles().stream().map(com.gymvip.security.PermissionCatalog::canonicalRole).noneMatch(READ_ROLES::contains)) throw StaffAccessPolicy.denied();
        var selected=scopes.operationalScope(auth,organization,branch);Client client=records.client(clientId);
        if(!selected.organizationId().equals(client.organizationId()) || selected.branchId()!=null && !selected.branchId().equals(client.branchId())) throw StaffAccessPolicy.denied();
        // Company-wide context does not validate a branch until the actual client is known.
        if(selected.branchId()==null) scopes.operationalScope(auth,selected.organizationId(),client.branchId());
        return client;
    }
    private void requireWriter(Authentication auth) {
        var actor=scopes.resolveActor(auth);
        if(actor.getRoles()==null || actor.getRoles().stream().map(com.gymvip.security.PermissionCatalog::canonicalRole).noneMatch(WRITE_ROLES::contains)) throw StaffAccessPolicy.denied();
    }
    private LocalDate today() {return LocalDate.now(clock.withZone(ZoneId.of("America/Lima")));}
}
