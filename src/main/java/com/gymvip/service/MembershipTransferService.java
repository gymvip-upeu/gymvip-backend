package com.gymvip.service;

import com.gymvip.dto.MembershipTransfer.*;
import com.gymvip.entity.Account;
import com.gymvip.exception.ConflictException;
import com.gymvip.repository.MembershipTransferRepository;
import com.gymvip.repository.MembershipTransferRepository.Context;
import com.gymvip.security.StaffAccessPolicy;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
public class MembershipTransferService {
    private final MembershipTransferRepository rows;
    private final TenantScopeResolver scopes;
    private final AuditService audit;
    public MembershipTransferService(MembershipTransferRepository rows,TenantScopeResolver scopes,AuditService audit){this.rows=rows;this.scopes=scopes;this.audit=audit;}
    private Account actor(String email){
        Account actor=scopes.resolveActorByEmail(email);
        if(!"ACTIVO".equals(actor.getStatus())||actor.isMustChangePassword())throw StaffAccessPolicy.denied();
        return actor;
    }
    private Account member(String email){Account actor=actor(email);if(!Set.of("CLIENTE").equals(actor.getRoles())||actor.isDirectoryOnly())throw StaffAccessPolicy.denied();return actor;}
    private Account manager(String email){
        Account actor=actor(email);
        if(!(StaffAccessPolicy.hasRole(actor,"SUPER_ADMIN")||StaffAccessPolicy.isCompanyAdmin(actor)
            ||StaffAccessPolicy.hasRole(actor,"GERENTE_GENERAL")||StaffAccessPolicy.hasRole(actor,"GERENTE_SEDE")))throw StaffAccessPolicy.denied();
        StaffAccessPolicy.requirePermission(actor,"memberships.renew");return actor;
    }
    private TenantScopeResolver.OperationalScope scope(Account actor,UUID company,UUID branch){
        var scope=scopes.operationalScopeForActor(actor,company,branch);
        // An explicitly assigned branch manager remains branch-limited even with another corporate role.
        if(StaffAccessPolicy.hasRole(actor,"GERENTE_SEDE")){
            UUID assigned=actor.getPrimaryBranchId();
            if(assigned==null||branch!=null&&!assigned.equals(branch))throw StaffAccessPolicy.denied();
            scopes.effectiveBranchId(actor,assigned);
            return new TenantScopeResolver.OperationalScope(scope.organizationId(),assigned);
        }
        return scope;
    }
    @Transactional(readOnly=true)
    public Eligibility eligibility(String email){
        Context c=rows.ownContext(member(email).getId(),false);
        if(c==null)return new Eligibility(null,null,null,null,null,false,"NO_UNAMBIGUOUS_MEMBERSHIP",null,List.of());
        UUID pending=rows.pending(c.client());
        var destinations=c.eligible()?rows.destinations(c.organization(),c.origin()):List.<Destination>of();
        String reason=!c.eligible()?c.reason():pending!=null?"PENDING_TRANSFER":destinations.isEmpty()?"NO_DESTINATION":"ELIGIBLE";
        return new Eligibility(c.membership(),c.organization(),c.origin(),c.originName(),c.planName(),"ELIGIBLE".equals(reason),reason,pending,destinations);
    }
    @Transactional(readOnly=true)
    public List<Transfer> ownHistory(String email){return rows.ownHistory(member(email).getId());}
    private String reason(String value){if(value==null||value.isBlank()||value.trim().length()>500)throw new IllegalArgumentException("Indica un motivo de hasta 500 caracteres.");return value.trim();}
    private void eligible(Context c,UUID membership,UUID destination){
        if(c==null||!c.eligible()||!Objects.equals(membership,c.membership()))throw new ConflictException("La membresía o su política ya no permite este traslado. Actualiza la elegibilidad.");
        if(rows.destinations(c.organization(),c.origin()).stream().noneMatch(d->d.id().equals(destination)))throw new ConflictException("Selecciona otra sede activa de la misma empresa.");
    }
    @Transactional
    public Transfer submit(String email,Create request){
        if(request==null||request.requestId()==null||request.membershipId()==null||request.destinationBranchId()==null)throw new IllegalArgumentException("Selecciona una membresía, una sede y la referencia de solicitud.");
        String reason=reason(request.reason());rows.lockRoles();Account actor=member(email);
        rows.lockAccount(actor.getId());
        var saved=rows.byRequest(actor.getId(),request.requestId());
        if(saved.isPresent()){
            var previous=saved.get();
            if(!previous.membershipId().equals(request.membershipId())||!previous.destinationBranchId().equals(request.destinationBranchId())||!previous.reason().equals(reason))throw new ConflictException("La referencia ya se utilizó para otro traslado.");
            return previous;
        }
        Context c=rows.ownContext(actor.getId(),true);eligible(c,request.membershipId(),request.destinationBranchId());
        if(rows.pending(c.client())!=null)throw new ConflictException("Ya tienes un traslado pendiente. Consulta su estado o cancélalo.");
        UUID id=rows.insert(c,new Create(request.requestId(),request.membershipId(),request.destinationBranchId(),reason),actor.getId());
        audit.recordEvent(email,"REQUEST_MEMBERSHIP_TRANSFER","MembershipTransfer",id.toString(),"Solicitud pendiente; cobertura conservada.");
        rows.notifyParticipants(id,"PENDIENTE");return rows.get(id);
    }
    @Transactional(readOnly=true)
    public List<Transfer> list(String email,UUID company,UUID branch){var scope=scope(manager(email),company,branch);return rows.list(scope.organizationId(),scope.branchId());}
    @Transactional
    public Transfer decide(String email,UUID company,UUID branch,UUID id,Decision decision){
        if(decision==null||decision.status()==null||!Set.of("APROBADA","RECHAZADA").contains(decision.status()))throw new IllegalArgumentException("Selecciona aprobar o rechazar.");
        String reason=reason(decision.reason());rows.lockRoles();Account actor=manager(email);var scope=scope(actor,company,branch);
        Transfer transfer=rows.lockTransfer(id);
        if(!scope.organizationId().equals(transfer.organizationId())||scope.branchId()!=null&&!scope.branchId().equals(transfer.originBranchId()))throw StaffAccessPolicy.denied();
        if(!"PENDIENTE".equals(transfer.status())){
            if(transfer.status().equals(decision.status())&&Objects.equals(transfer.decisionReason(),reason))return transfer;
            throw new ConflictException("La solicitud ya tiene una decisión. Actualiza el listado.");
        }
        if("APROBADA".equals(decision.status())){
            Context c=rows.contextForTransfer(id);eligible(c,transfer.membershipId(),transfer.destinationBranchId());
            if(!c.organization().equals(transfer.organizationId())||!c.origin().equals(transfer.originBranchId()))throw new ConflictException("La sede del socio cambió. Revisa su solicitud.");
            rows.apply(c,transfer.destinationBranchId());
        }
        rows.finish(id,decision.status(),reason,actor.getId());
        audit.recordEvent(email,"DECIDE_MEMBERSHIP_TRANSFER","MembershipTransfer",id.toString(),decision.status());
        rows.notifyParticipants(id,decision.status());return rows.get(id);
    }
    @Transactional
    public Transfer cancel(String email,UUID id){
        rows.lockRoles();Account actor=member(email);Transfer transfer=rows.lockOwnedTransfer(actor.getId(),id);
        if("CANCELADA".equals(transfer.status()))return transfer;
        if(!"PENDIENTE".equals(transfer.status()))throw new ConflictException("Solo puedes cancelar una solicitud pendiente.");
        rows.finish(id,"CANCELADA","Cancelada por el solicitante",actor.getId());
        audit.recordEvent(email,"CANCEL_MEMBERSHIP_TRANSFER","MembershipTransfer",id.toString(),"Cancelación solicitada por el socio.");
        rows.notifyParticipants(id,"CANCELADA");return rows.get(id);
    }
    @Transactional(readOnly=true)
    public Policy policy(String email,UUID company,UUID plan){
        Account actor=actor(email);StaffAccessPolicy.requirePermission(actor,"plans.read");
        UUID org=scopes.operationalScopeForActor(actor,company,null).organizationId();return rows.policy(plan,org,false);
    }
    @Transactional
    public Policy setPolicy(String email,UUID company,UUID plan,PolicyChange change){
        if(change==null||change.allowed()==null||change.expectedRevision()<0)throw new IllegalArgumentException("Indica la política y una revisión válida.");
        String reason=reason(change.reason());rows.lockRoles();Account actor=actor(email);
        if(!(StaffAccessPolicy.hasRole(actor,"SUPER_ADMIN")||StaffAccessPolicy.isCompanyAdmin(actor)||StaffAccessPolicy.hasRole(actor,"GERENTE_GENERAL"))
            ||StaffAccessPolicy.hasRole(actor,"GERENTE_SEDE"))throw StaffAccessPolicy.denied();
        StaffAccessPolicy.requirePermission(actor,"plans.manage");UUID org=scope(actor,company,null).organizationId();
        Policy current=rows.policy(plan,org,true);
        if(current.revision()!=change.expectedRevision())throw new ConflictException("La política cambió. Actualiza el plan antes de modificarla.");
        if(current.allowed()==change.allowed())return current;
        rows.policy(plan,change.allowed());
        audit.recordEvent(email,"SET_MEMBERSHIP_TRANSFER_POLICY","Plan",plan.toString(),"Traslados="+change.allowed()+"; revisión="+(current.revision()+1)+"; motivo="+reason);
        return rows.policy(plan,org,false);
    }
}
