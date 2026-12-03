package com.gymvip.model;

import com.gymvip.entity.Account;
import com.gymvip.security.StaffAccessPolicy;
import org.springframework.security.access.AccessDeniedException;
import java.util.*;

/** Every row is authorized independently; a spreadsheet never supplies actor privileges. */
public final class DataImportPolicy {
    private DataImportPolicy() {}
    public enum Dataset { COMPLETO, PERSONAL, INVENTARIO }
    public static boolean inventoryAllowed(Account actor) {
        return com.gymvip.security.PermissionCatalog.hasPermission(actor.getRoles(), "inventory.adjust");
    }
    public enum Kind { GLOBAL_MULTIEMPRESA, EMPRESA, SEDE }
    public record Scope(boolean platform, boolean companyWide, UUID organizationId, UUID branchId) {
        public Kind kind() {
            if (branchId != null) return Kind.SEDE;
            return organizationId == null && platform ? Kind.GLOBAL_MULTIEMPRESA : Kind.EMPRESA;
        }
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
        return scope(actor, requestedOrganization, requestedBranch, null);
    }
    public static Scope scope(Account actor, UUID requestedOrganization, UUID requestedBranch, String requestedKind) {
        return scope(actor,requestedOrganization,requestedBranch,requestedKind,actor.getOrganizationId());
    }
    public static Scope scope(Account actor,UUID requestedOrganization,UUID requestedBranch,String requestedKind,UUID resolvedActorOrganization) {
        boolean platform=actor.getRoles().contains("SUPER_ADMIN");
        boolean company=platform || StaffAccessPolicy.isCompanyAdmin(actor) || StaffAccessPolicy.hasRole(actor,"ADMIN") || StaffAccessPolicy.hasRole(actor,"GERENTE_GENERAL");
        if (!company && !StaffAccessPolicy.hasRole(actor,"GERENTE_SEDE")) throw denied();
        UUID own=resolvedActorOrganization;
        if(!platform&&own==null)throw denied();
        if (!platform && requestedOrganization!=null && !own.equals(requestedOrganization)) throw denied();
        UUID org=platform ? requestedOrganization : own;
        UUID branch=company ? requestedBranch : actor.getPrimaryBranchId();
        if (!company && (branch==null || requestedBranch!=null && !requestedBranch.equals(branch))) throw denied();
        if (platform && branch!=null && org==null) throw new IllegalArgumentException("Selecciona una empresa antes de seleccionar la sede.");
        if (requestedKind == null || requestedKind.isBlank()) return new Scope(platform,company && branch == null,org,branch);
        Kind kind;
        try { kind=Kind.valueOf(requestedKind); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("Alcance de importación inválido."); }
        return switch (kind) {
            case GLOBAL_MULTIEMPRESA -> {
                if (!platform) throw denied();
                if (requestedOrganization != null || requestedBranch != null) {
                    throw new IllegalArgumentException("El alcance global no requiere empresa ni sede.");
                }
                yield new Scope(true,true,null,null);
            }
            case EMPRESA -> {
                if (!company) throw denied();
                if (org == null || requestedBranch != null) {
                    throw new IllegalArgumentException("Selecciona solo la empresa para este alcance.");
                }
                yield new Scope(platform,true,org,null);
            }
            case SEDE -> {
                if (org == null || branch == null) throw new IllegalArgumentException("Selecciona empresa y sede activas.");
                yield new Scope(platform,false,org,branch);
            }
        };
    }
    public static boolean canImportRole(Account actor,String role) {
        return !Set.of("SUPER_ADMIN","SOPORTE_PLATAFORMA","ADMIN_EMPRESA","ADMIN").contains(role) && StaffAccessPolicy.canDelegate(actor,role);
    }
    public static AccessDeniedException denied() { return new AccessDeniedException("La fila está fuera de la empresa, sede o rol autorizado."); }
}
