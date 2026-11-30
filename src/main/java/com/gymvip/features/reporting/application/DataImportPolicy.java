package com.gymvip.features.reporting.application;

import com.gymvip.entity.Account;
import com.gymvip.security.StaffAccessPolicy;
import org.springframework.security.access.AccessDeniedException;
import java.util.*;

/** Every row is authorized independently; a spreadsheet never supplies actor privileges. */
public final class DataImportPolicy {
    private DataImportPolicy() {}
    public record Scope(boolean platform, boolean companyWide, UUID organizationId, UUID branchId) {
        public void requireOrganization(UUID target) {
            if (target == null || organizationId != null && !organizationId.equals(target)) throw denied();
        }
        public void requireBranch(UUID organization, UUID branch) {
            requireOrganization(organization);
            if (branch == null || branchId != null && !branchId.equals(branch)) throw denied();
        }
        public void requireCompanyWrite() { if (!companyWide) throw denied(); }
    }
    public static Scope scope(Account actor, UUID requestedOrganization, UUID requestedBranch) {
        boolean platform=StaffAccessPolicy.hasRole(actor,"SUPER_ADMIN");
        boolean company=platform || StaffAccessPolicy.isCompanyAdmin(actor) || StaffAccessPolicy.hasRole(actor,"ADMIN") || StaffAccessPolicy.hasRole(actor,"GERENTE_GENERAL");
        if (!company && !StaffAccessPolicy.hasRole(actor,"GERENTE_SEDE")) throw denied();
        UUID own=StaffAccessPolicy.organization(actor);
        if (!platform && requestedOrganization!=null && !own.equals(requestedOrganization)) throw denied();
        UUID org=platform ? requestedOrganization : own;
        UUID branch=company ? requestedBranch : actor.getPrimaryBranchId();
        if (!company && (branch==null || requestedBranch!=null && !requestedBranch.equals(branch))) throw denied();
        if (platform && branch!=null && org==null) throw new IllegalArgumentException("Selecciona una empresa antes de seleccionar la sede.");
        return new Scope(platform,company,org,branch);
    }
    public static boolean canImportRole(Account actor,String role) {
        return !Set.of("SUPER_ADMIN","SOPORTE_PLATAFORMA","ADMIN_EMPRESA","ADMIN").contains(role) && StaffAccessPolicy.canDelegate(actor,role);
    }
    public static AccessDeniedException denied() { return new AccessDeniedException("La fila está fuera de la empresa, sede o rol autorizado."); }
}
