package com.gymvip.service;

import com.gymvip.model.DataImportPolicy;

import com.gymvip.entity.Account;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;

@Service
public class DataImportFailureAudit {
    private final JdbcTemplate jdbc;
    public DataImportFailureAudit(JdbcTemplate jdbc){this.jdbc=jdbc;}
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void record(UUID id,Account actor,DataImportPolicy.Scope scope,String filename,String hash){
        jdbc.update("INSERT INTO data_import_batches(id,actor_id,actor_email,organization_id,branch_id,filename,file_hash,status,error_count,summary) VALUES (?,?,?,?,?,?,?,'FAILED',1,'Importación rechazada o revertida. No se aplicaron cambios parciales.')",id,actor.getId(),actor.getEmail(),scope.organizationId(),scope.branchId(),filename,hash);
    }
}
