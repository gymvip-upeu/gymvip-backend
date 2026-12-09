package com.gymvip.service;

import com.gymvip.exception.ConflictException;
import com.gymvip.integration.ApiPeruDevRucClient;
import com.gymvip.model.PlanAccessTerms;
import com.gymvip.repository.CorporateMembershipRepository;
import com.gymvip.repository.MembershipAccessRepository;
import com.gymvip.repository.MembershipAccessRepository.Client;
import com.gymvip.repository.MembershipAccessRepository.Period;
import com.gymvip.security.PermissionCatalog;
import com.gymvip.security.StaffAccessPolicy;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.time.*;
import java.util.*;

@Service
public class CorporateMembershipService {
    private static final Set<String> READ=Set.of("SUPER_ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION","CAJERO","AUDITOR_EMPRESA");
    private static final Set<String> CONFIGURE=Set.of("SUPER_ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL");
    private static final Set<String> MANAGE=Set.of("SUPER_ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE_SEDE","RECEPCION","CAJERO");
    public record Summary(UUID clientId,UUID periodId,LocalDate asOfDate,int maxMembers,boolean paid,boolean cancelled,
                          boolean canConfigure,boolean canManage,CorporateMembershipRepository.Contract contract,List<CorporateMembershipRepository.Nominee> nominees) {}
    private final CorporateMembershipRepository contracts;
    private final MembershipAccessRepository records;
    private final TenantScopeResolver scopes;
    private final AuditService audit;
    private final Clock clock;
    public CorporateMembershipService(CorporateMembershipRepository contracts,MembershipAccessRepository records,TenantScopeResolver scopes,AuditService audit,Clock clock){
        this.contracts=contracts;this.records=records;this.scopes=scopes;this.audit=audit;this.clock=clock;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Summary summary(Authentication auth,UUID organization,UUID branch,UUID payer,UUID period){
        authorize(auth,organization,branch,payer);Period p=period(payer,period,false,false);
        var contract=contracts.contract(contracts.membership(period),false).orElse(null);
        checkScope(contract,records.client(payer));
        return result(auth,payer,p,contract);
    }
    @Transactional
    public Summary create(Authentication auth,UUID organization,UUID branch,UUID payer,UUID period,UUID request,String ruc,String name){
        require(auth,CONFIGURE);authorize(auth,organization,branch,payer);records.lockClients(payer);
        Client holder=authorize(auth,organization,branch,payer);Period p=period(payer,period,true,true);
        if(request==null || !ApiPeruDevRucClient.validRuc(ruc) || name==null || name.isBlank() || name.strip().length()>160)
            throw new IllegalArgumentException("Revisa RUC, nombre del patrocinador y referencia del intento.");
        name=name.strip();UUID membership=contracts.membership(period);
        var previous=contracts.request(request).orElse(null);
        if(previous!=null){
            if(!previous.membershipId().equals(membership)||!previous.sponsorRuc().equals(ruc)||!previous.sponsorName().equals(name))throw new ConflictException("El intento corresponde a otro contrato. Actualiza el estado.");
            checkScope(previous,holder);return result(auth,payer,p,previous);
        }
        if(contracts.contract(membership,true).isPresent())throw new ConflictException("La membresía ya tiene un contrato corporativo. Consulta sus datos antes de repetir.");
        String code="COR-"+UUID.randomUUID().toString().replace("-","").substring(0,10).toUpperCase(Locale.ROOT);
        contracts.create(membership,request,code,holder.organizationId(),holder.branchId(),ruc,name,scopes.resolveActor(auth).getId());
        audit.recordEvent(auth.getName(),"CREATE_CORPORATE_CONTRACT","Membership",membership.toString(),"Contrato="+code);
        return result(auth,payer,p,contracts.contract(membership,false).orElseThrow());
    }
    @Transactional
    public Summary nominate(Authentication auth,UUID organization,UUID branch,UUID payer,UUID period,UUID nominee,boolean consent,long revision){
        require(auth,MANAGE);authorize(auth,organization,branch,payer);
        if(nominee==null || !consent)throw new IllegalArgumentException("Selecciona una ficha y confirma su consentimiento o el de su representante legal.");
        authorize(auth,organization,branch,nominee);records.lockClients(payer,nominee);
        Client holder=authorize(auth,organization,branch,payer),member=authorize(auth,organization,branch,nominee);
        if(!holder.branchId().equals(member.branchId())||!"ACTIVO".equals(member.status()))throw StaffAccessPolicy.denied();
        Period p=period(payer,period,true,true);var contract=locked(payer,p,revision);
        var nominees=contracts.nominees(period);
        if(nominees.stream().noneMatch(n->n.clientId().equals(nominee))&&nominees.size()>=p.accessTerms().maxMembers())throw new ConflictException("El período alcanzó su límite de personas distintas. Una baja no transfiere la plaza.");
        if(contracts.overlapping(nominee,period,p.startDate(),p.endExclusive()))throw new ConflictException("La persona ya tiene cobertura que se solapa con este período.");
        contracts.nominate(period,nominee,scopes.resolveActor(auth).getId());contracts.advance(contract.membershipId());
        audit.recordEvent(auth.getName(),"NOMINATE_CORPORATE_MEMBER","MembershipPeriod",period.toString(),"Beneficiario="+nominee);
        return result(auth,payer,p,contracts.contract(contract.membershipId(),false).orElseThrow());
    }
    @Transactional
    public Summary revoke(Authentication auth,UUID organization,UUID branch,UUID payer,UUID period,UUID nominee,long revision){
        require(auth,MANAGE);authorize(auth,organization,branch,payer);authorize(auth,organization,branch,nominee);
        records.lockClients(payer,nominee);authorize(auth,organization,branch,payer);authorize(auth,organization,branch,nominee);
        Period p=period(payer,period,true,false);var contract=locked(payer,p,revision);
        if(!contracts.revoke(period,nominee,scopes.resolveActor(auth).getId()))throw new ConflictException("La persona ya no está nominada. Actualiza la nómina.");
        contracts.advance(contract.membershipId());audit.recordEvent(auth.getName(),"REVOKE_CORPORATE_MEMBER","MembershipPeriod",period.toString(),"Beneficiario="+nominee);
        return result(auth,payer,p,contracts.contract(contract.membershipId(),false).orElseThrow());
    }
    private CorporateMembershipRepository.Contract locked(UUID payer,Period p,long revision){
        var contract=contracts.contract(contracts.membership(p.id()),true).orElseThrow(()->new ConflictException("Registra primero el contrato corporativo del pagador."));
        checkScope(contract,records.client(payer));
        if(revision<1||revision==Long.MAX_VALUE||revision!=contract.revision())throw new ConflictException("El contrato o su nómina cambiaron. Actualiza antes de guardar.");
        return contract;
    }
    private Period period(UUID payer,UUID period,boolean lock,boolean requirePaid){
        Period value=records.period(payer,period,lock);
        if(value.accessTerms().mode()!=PlanAccessTerms.Mode.CORPORATE)throw new ConflictException("Selecciona un período de modalidad corporativa.");
        if(requirePaid&&(!value.paid()||value.cancelled()||!value.endExclusive().isAfter(today())))throw new ConflictException("Necesitas un período corporativo pagado, no cancelado y vigente o por comenzar.");
        return value;
    }
    private Client authorize(Authentication auth,UUID organization,UUID branch,UUID client){
        require(auth,READ);var scope=scopes.operationalScope(auth,organization,branch);Client value=records.client(client);
        if(!scope.organizationId().equals(value.organizationId())||scope.branchId()!=null&&!scope.branchId().equals(value.branchId()))throw StaffAccessPolicy.denied();
        scopes.operationalScope(auth,scope.organizationId(),value.branchId());return value;
    }
    private void checkScope(CorporateMembershipRepository.Contract contract,Client payer){
        if(contract!=null&&(!contract.organizationId().equals(payer.organizationId())||!contract.branchId().equals(payer.branchId())))throw StaffAccessPolicy.denied();
    }
    private boolean has(Authentication auth,Set<String> roles){var actual=scopes.resolveActor(auth).getRoles();return actual!=null&&actual.stream().map(PermissionCatalog::canonicalRole).anyMatch(roles::contains);}
    private void require(Authentication auth,Set<String> roles){if(!has(auth,roles))throw StaffAccessPolicy.denied();}
    private Summary result(Authentication auth,UUID payer,Period p,CorporateMembershipRepository.Contract contract){
        boolean available=p.paid()&&!p.cancelled()&&p.endExclusive().isAfter(today());
        boolean writable=auth.getAuthorities().stream().anyMatch(value->"memberships.create".equals(value.getAuthority()));
        return new Summary(payer,p.id(),today(),p.accessTerms().maxMembers(),p.paid(),p.cancelled(),available&&writable&&contract==null&&has(auth,CONFIGURE),available&&writable&&contract!=null&&has(auth,MANAGE),contract,contracts.nominees(p.id()));
    }
    private LocalDate today(){return LocalDate.now(clock.withZone(ZoneId.of("America/Lima")));}
}
