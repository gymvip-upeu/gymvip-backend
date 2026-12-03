package com.gymvip.service;

import com.gymvip.dto.BranchManager.Candidate;
import com.gymvip.dto.BranchManager.View;
import com.gymvip.entity.Account;
import com.gymvip.exception.ConflictException;
import com.gymvip.repository.BranchManagerRepository;
import com.gymvip.repository.AccountRepository;
import com.gymvip.security.StaffAccessPolicy;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.UUID;

@Service
public class BranchManagerService {
    private final TenantScopeResolver scope;
    private final BranchManagerRepository rows;
    private final AuditService audit;
    private final AccountRepository accounts;

    public BranchManagerService(TenantScopeResolver scope,BranchManagerRepository rows,AuditService audit,AccountRepository accounts) {
        this.accounts=accounts;
        this.scope=scope;
        this.rows=rows;
        this.audit=audit;
    }

    private Account operator(String email) {
        var actor=scope.resolveActorByEmail(email);
        if (!"ACTIVO".equals(actor.getStatus()) || actor.isMustChangePassword() ||
                !(StaffAccessPolicy.hasRole(actor,"SUPER_ADMIN") || StaffAccessPolicy.isCompanyAdmin(actor)
                  || StaffAccessPolicy.hasRole(actor,"GERENTE_GENERAL"))) throw StaffAccessPolicy.denied();
        StaffAccessPolicy.requirePermission(actor,"branches.manage");
        return actor;
    }

    @Transactional(readOnly=true)
    public View get(String email,UUID selectedCompany,UUID branch) {
        UUID company=scope.operationalScopeForActor(operator(email),selectedCompany,branch).organizationId();
        var current=rows.branch(company,branch,false);
        return view(company,branch,current,rows.candidates(company,branch));
    }

    @Transactional
    public View assign(String email,UUID selectedCompany,UUID branch,UUID requested,long expectedRevision) {
        accounts.lockStaffRoleChanges();
        var actor=operator(email);
        UUID company=scope.operationalScopeForActor(actor,selectedCompany,branch).organizationId();
        var current=rows.branch(company,branch,true);
        var candidates=rows.candidates(company,branch);
        if(candidates.stream().noneMatch(candidate->candidate.accountId().equals(requested)))
            throw new ConflictException("El colaborador debe estar activo y autorizado como gerente de esta sede.");
        if(requested.equals(current.manager())) return view(company,branch,current,candidates);
        if(current.revision()!=expectedRevision)
            throw new ConflictException("La asignación cambió. Actualiza la sede antes de reemplazar al gerente.");
        long revision=current.revision()+1;
        rows.record(company,branch,current.manager(),requested,revision,actor.getId());
        audit.recordEvent(email,"ASSIGN_BRANCH_MANAGER","Branch",branch.toString(),"Revisión "+revision);
        return view(company,branch,new BranchManagerRepository.Current(requested,revision),candidates);
    }

    private View view(UUID company,UUID branch,BranchManagerRepository.Current current,List<Candidate> candidates) {
        Candidate manager=candidates.stream().filter(candidate->candidate.accountId().equals(current.manager())).findFirst().orElse(null);
        return new View(branch,company,manager==null?"PENDING":"ASSIGNED",manager,candidates,current.revision());
    }
}
