package com.gymvip.features.reporting.application;

import com.gymvip.features.reporting.dto.DataImportDtos.*;
import org.springframework.web.multipart.MultipartFile;
import java.util.List;
import java.util.UUID;

public interface DataImportService {
    byte[] getTemplate(String type, String actor, UUID organizationId, UUID branchId);
    DataImportPreviewResponse previewImport(MultipartFile file, String actor, UUID organizationId, UUID branchId, String decisions);
    DataImportResultResponse confirmImport(MultipartFile file, String actor, UUID organizationId, UUID branchId, String mode, String decisions, String previewHash, boolean sendInvitations);
    List<ImportHistoryItem> getImportHistory(String actor, UUID organizationId, UUID branchId);
}
