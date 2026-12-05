package com.gymvip.service;

import com.gymvip.dto.DataExportDtos.MemberPage;
import com.gymvip.dto.DataExportDtos.Page;
import com.gymvip.dto.DataExportDtos.Staff;
import com.gymvip.dto.DataExportDtos.Inventory;
import com.gymvip.dto.DataExportDtos.Asset;
import com.gymvip.dto.DataExportDtos.Kardex;
import com.gymvip.model.DataImportPolicy;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.DataExportRepository;
import com.gymvip.security.StaffAccessPolicy;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;
import java.util.List;

@Service
public class DataExportService {
    public static final int MAX_PAGE_SIZE=200, MAX_EXPORT_ROWS=10000;
    private final AccountRepository accounts;
    private final TenantScopeResolver tenants;
    private final JdbcTemplate jdbc;
    private final DataExportRepository exports;
    private final AuditService audit;
    public DataExportService(AccountRepository accounts,TenantScopeResolver tenants,JdbcTemplate jdbc,
                             DataExportRepository exports,AuditService audit) {
        this.accounts=accounts;this.tenants=tenants;this.jdbc=jdbc;this.exports=exports;this.audit=audit;
    }

    /** A page and its audit commit together; failure to audit prevents delivery. */
    @Transactional(isolation=Isolation.REPEATABLE_READ)
    public MemberPage members(String email,String requestedScope,UUID org,UUID branch,int page,int size) {
        var scope=authorize(email,requestedScope,org,branch,null);
        var window=window(page,size);
        var result=page(email,scope,window,exports.count(scope),exports.members(scope,window.limit(),window.offset()),"EXPORT_MEMBERS_PAGE");
        return new MemberPage(result.scope(),result.page(),result.size(),result.totalElements(),result.totalPages(),result.hasNext(),result.capped(),result.items());
    }
    @Transactional(isolation=Isolation.REPEATABLE_READ)
    public Page<Staff> staff(String email,String requestedScope,UUID org,UUID branch,int page,int size) {
        var scope=authorize(email,requestedScope,org,branch,"employees.read");
        var window=window(page,size);
        return page(email,scope,window,exports.countStaff(scope),exports.staff(scope,window.limit(),window.offset()),"EXPORT_STAFF_PAGE");
    }
    @Transactional(isolation=Isolation.REPEATABLE_READ)
    public Page<Inventory> inventory(String email,String requestedScope,UUID org,UUID branch,int page,int size) {
        var scope=authorize(email,requestedScope,org,branch,"inventory.read");
        var window=window(page,size);
        return page(email,scope,window,exports.countInventory(scope),exports.inventory(scope,window.limit(),window.offset()),"EXPORT_INVENTORY_PAGE");
    }
    @Transactional(isolation=Isolation.REPEATABLE_READ)
    public Page<Asset> assets(String email,String requestedScope,UUID org,UUID branch,int page,int size) {
        var scope=authorize(email,requestedScope,org,branch,"inventory.read");
        var window=window(page,size);
        return page(email,scope,window,exports.countAssets(scope),exports.assets(scope,window.limit(),window.offset()),"EXPORT_ASSETS_PAGE");
    }
    @Transactional(isolation=Isolation.REPEATABLE_READ)
    public Page<Kardex> kardex(String email,String requestedScope,UUID org,UUID branch,int page,int size) {
        var scope=authorize(email,requestedScope,org,branch,"inventory.read");
        var window=window(page,size);
        return page(email,scope,window,exports.countKardex(scope),exports.kardex(scope,window.limit(),window.offset()),"EXPORT_KARDEX_PAGE");
    }
    private DataImportPolicy.Scope authorize(String email,String requestedScope,UUID org,UUID branch,String permission) {
        var actor=StaffAccessPolicy.actor(accounts,email);
        if(permission!=null)StaffAccessPolicy.requirePermission(actor,permission);
        if(requestedScope==null || requestedScope.isBlank()) throw new IllegalArgumentException("Selecciona el alcance de exportación.");
        // Staff directory restrictions apply even when a branch manager also holds a corporate role.
        if("employees.read".equals(permission) && StaffAccessPolicy.hasRole(actor,"GERENTE_SEDE")) {
            UUID assigned=actor.getPrimaryBranchId();
            if(assigned==null || !"SEDE".equals(requestedScope) || branch!=null && !assigned.equals(branch))
                throw DataImportPolicy.denied();
            branch=assigned;
        }
        boolean platform=actor.getRoles().contains("SUPER_ADMIN");
        UUID own=platform?null:tenants.effectiveOrganizationId(actor,null);
        var scope=DataImportPolicy.scope(actor,org,branch,requestedScope,own);
        if(scope.organizationId()!=null && jdbc.queryForObject(
                "SELECT count(*) FROM organizations WHERE id=? AND status='ACTIVO'",Integer.class,scope.organizationId())!=1)
            throw DataImportPolicy.denied();
        if(scope.branchId()!=null && jdbc.queryForObject(
                "SELECT count(*) FROM branches WHERE id=? AND organization_id=? AND status='ACTIVO'",Integer.class,
                scope.branchId(),scope.organizationId())!=1) throw DataImportPolicy.denied();
        return scope;
    }
    private record Window(int page,int size,int offset,int limit) {}
    private Window window(int page,int size) {
        if(page<0 || size<1 || size>MAX_PAGE_SIZE || (long)page*size>=MAX_EXPORT_ROWS)
            throw new IllegalArgumentException("Selecciona una página válida, de hasta 200 filas y dentro del límite de 10000 registros.");
        int offset=page*size;
        return new Window(page,size,offset,Math.min(size,MAX_EXPORT_ROWS-offset));
    }
    private <T> Page<T> page(String email,DataImportPolicy.Scope scope,Window window,long total,List<T> items,String action) {
        long available=Math.min(total,MAX_EXPORT_ROWS);
        int page=window.page(),size=window.size();
        int totalPages=(int)((available+size-1)/size);
        audit.recordEvent(email,action,"DataExport",null,
                "scope="+scope.kind()+"; organization="+scope.organizationId()+"; branch="+scope.branchId()
                        +"; page="+page+"; size="+size+"; returned="+items.size()+"; capped="+(total>MAX_EXPORT_ROWS));
        return new Page<>(scope.kind().name(),page,size,total,totalPages,page+1<totalPages,total>MAX_EXPORT_ROWS,items);
    }
}
