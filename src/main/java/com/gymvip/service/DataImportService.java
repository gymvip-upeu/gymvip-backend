package com.gymvip.service;

import com.gymvip.dto.DataImportDtos.*;
import com.gymvip.model.DataImportPolicy.Dataset;
import org.springframework.web.multipart.MultipartFile;
import java.util.List;
import java.util.UUID;

public interface DataImportService {
    ImportScopes getImportScopes(String actor);
    default byte[] getTemplate(String type, String actor, UUID organizationId, UUID branchId, String scope) {
        return getTemplate(type,actor,organizationId,branchId,scope,Dataset.COMPLETO);
    }
    byte[] getTemplate(String type, String actor, UUID organizationId, UUID branchId, String scope,
                       Dataset dataset);
    DataImportPreviewResponse previewImport(MultipartFile file, String actor, UUID organizationId, UUID branchId, String decisions, String scope);
    byte[] correctedWorkbook(MultipartFile file,String actor,UUID organizationId,UUID branchId,String decisions,String previewHash,String scope);
    DataImportResultResponse confirmImport(MultipartFile file, String actor, UUID organizationId, UUID branchId, String mode,
            String decisions, String previewHash, boolean sendInvitations, String scope);
    List<ImportHistoryItem> getImportHistory(String actor, UUID organizationId, UUID branchId, String scope);
    ImportHistoryDetail getImportHistoryDetail(String actor, UUID organizationId, UUID branchId, String scope, UUID batchId);

    default byte[] getTemplate(String type, String actor, UUID organizationId, UUID branchId) {
        return getTemplate(type, actor, organizationId, branchId, null);
    }
    default DataImportPreviewResponse previewImport(MultipartFile file, String actor, UUID organizationId, UUID branchId, String decisions) {
        return previewImport(file, actor, organizationId, branchId, decisions, null);
    }
    default DataImportResultResponse confirmImport(MultipartFile file, String actor, UUID organizationId, UUID branchId, String mode,
            String decisions, String previewHash, boolean sendInvitations) {
        return confirmImport(file, actor, organizationId, branchId, mode, decisions, previewHash, sendInvitations, null);
    }
    default List<ImportHistoryItem> getImportHistory(String actor, UUID organizationId, UUID branchId) {
        return getImportHistory(actor, organizationId, branchId, null);
    }
}
