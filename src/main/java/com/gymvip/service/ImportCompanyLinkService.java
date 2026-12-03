package com.gymvip.service;

import com.gymvip.exception.ConflictException;
import com.gymvip.repository.ImportCompanyLinkRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;

@Service
public class ImportCompanyLinkService {
    private final CompanyOnboardingCommandService onboarding;
    private final ImportCompanyLinkRepository links;
    private final AuditService audit;

    public ImportCompanyLinkService(CompanyOnboardingCommandService onboarding,ImportCompanyLinkRepository links,AuditService audit) {
        this.onboarding=onboarding;
        this.links=links;
        this.audit=audit;
    }

    public record Receipt(UUID batchId,String companyCode,UUID companyRequestId,UUID organizationId,String status) {}

    public record Detail(UUID batchId,String companyCode,String ruc,String contactEmail,UUID companyRequestId,
                         UUID organizationId,String status,boolean busy) {
        @Override public String toString() { return "Detail[company import]"; }
    }

    @Transactional
    public Detail detail(String actor,UUID batch,String company) {
        onboarding.authorizeImportOperator(actor);
        var stage=links.read(batch,company,false);
        var approved=stage.request()==null?null:onboarding.authorizeImportLink(actor,stage.request());
        String status=approved==null ? (stage.linkRequired()?"UNLINKED":"LEGACY_RUC")
                : (approved.ready()?"READY":"WAITING_ACTIVATION");
        return new Detail(batch,company,stage.ruc(),stage.email(),stage.request(),
                approved==null?null:approved.organization(),status,stage.busy());
    }

    @Transactional
    public Receipt link(String actor,UUID batch,String company,UUID request) {
        var approved=onboarding.authorizeImportLink(actor,request);
        var stage=links.read(batch,company,true);
        if(!approved.ruc().equals(stage.ruc()) || !approved.contactEmail().trim().equalsIgnoreCase(stage.email().trim()))
            throw new ConflictException("El RUC y el correo del contacto deben coincidir con el expediente aprobado.");
        if(stage.request()!=null && !request.equals(stage.request()))
            throw new ConflictException("La declaración ya está vinculada a otro expediente.");
        if(stage.request()==null) {
            if(stage.busy()) throw new ConflictException("El lote tiene una confirmación en curso. Reintenta al finalizar.");
            links.link(batch,company,request,approved.actor());
            audit.recordEvent(actor,"LINK_IMPORT_COMPANY","ImportBatch",batch.toString(),"Expediente aprobado "+request);
        }
        return new Receipt(batch,company,request,approved.organization(),approved.ready()?"READY":"WAITING_ACTIVATION");
    }
}
