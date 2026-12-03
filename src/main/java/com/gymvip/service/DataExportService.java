package com.gymvip.service;

import com.gymvip.dto.DataExportDtos.MemberPage;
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
        var actor=StaffAccessPolicy.actor(accounts,email);
        if(requestedScope==null || requestedScope.isBlank()) throw new IllegalArgumentException("Selecciona el alcance de exportación.");
        boolean platform=actor.getRoles().contains("SUPER_ADMIN");
        UUID own=platform?null:tenants.effectiveOrganizationId(actor,null);
        var scope=DataImportPolicy.scope(actor,org,branch,requestedScope,own);
        if(scope.organizationId()!=null && jdbc.queryForObject(
                "SELECT count(*) FROM organizations WHERE id=? AND status='ACTIVO'",Integer.class,scope.organizationId())!=1)
            throw DataImportPolicy.denied();
        if(scope.branchId()!=null && jdbc.queryForObject(
                "SELECT count(*) FROM branches WHERE id=? AND organization_id=? AND status='ACTIVO'",Integer.class,
                scope.branchId(),scope.organizationId())!=1) throw DataImportPolicy.denied();
        if(page<0 || size<1 || size>MAX_PAGE_SIZE || (long)page*size>=MAX_EXPORT_ROWS)
            throw new IllegalArgumentException("Selecciona una página válida, de hasta 200 filas y dentro del límite de 10000 registros.");
        int offset=page*size;
        long total=exports.count(scope),available=Math.min(total,MAX_EXPORT_ROWS);
        int totalPages=(int)((available+size-1)/size);
        var items=exports.members(scope,Math.min(size,MAX_EXPORT_ROWS-offset),offset);
        audit.recordEvent(email,"EXPORT_MEMBERS_PAGE","DataExport",null,
                "scope="+scope.kind()+"; organization="+scope.organizationId()+"; branch="+scope.branchId()
                        +"; page="+page+"; size="+size+"; returned="+items.size()+"; capped="+(total>MAX_EXPORT_ROWS));
        return new MemberPage(scope.kind().name(),page,size,total,totalPages,page+1<totalPages,total>MAX_EXPORT_ROWS,items);
    }
}
