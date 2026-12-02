package com.gymvip.dto;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Colección de DTOs tipados para el Centro de Importación y Migración Masiva Integral (Fase 5).
 * Soporta análisis de múltiples hojas Excel, dependencias relacionales, dry-run y auditoría.
 */
public class DataImportDtos {

    public record SheetSummary(
            String sheetName,
            String entityType,
            int totalRows,
            int validRows,
            int invalidRows,
            int duplicateRows,
            int newRows,
            int existingRows
    ) {}

    public record RowIssue(
            int rowNumber,
            String severity, // "ERROR", "WARNING"
            String field,
            String message
    ) {}

    public record RowPreview(
            int rowNumber,
            String entityCode,
            String status,
            List<String> issues,
            Map<String, Object> data,
            List<Diagnostic> diagnostics
    ) {
        public RowPreview(int rowNumber,String entityCode,String status,List<String> issues,Map<String,Object> data) {
            this(rowNumber,entityCode,status,issues,data,List.of());
        }
    }

    public record Diagnostic(String field,String code,String message,String suggestion,String dependencyType,String requiredAction) {}

    public record DataImportPreviewResponse(
            String filename,
            long fileSizeBytes,
            int totalSheets,
            int totalRecords,
            int validRecords,
            int invalidRecords,
            List<SheetSummary> sheetSummaries,
            Map<String, List<RowPreview>> sampleRowsBySheet,
            List<String> dependencyIssues,
            boolean readyForImport,
            String previewHash,
            int stagedRecords,
            String scope,
            String resumedBatchId,
            List<ImportUnit> batches
    ) {
        public DataImportPreviewResponse(String filename, long fileSizeBytes, int totalSheets, int totalRecords,
                int validRecords, int invalidRecords, List<SheetSummary> summaries, Map<String, List<RowPreview>> rows,
                List<String> issues, boolean ready, String hash, int staged) {
            this(filename, fileSizeBytes, totalSheets, totalRecords, validRecords, invalidRecords, summaries, rows, issues,
                    ready, hash, staged, null, null, List.of());
        }
    }

    public record DataImportResultResponse(
            String importId,
            String status,
            String actor,
            String timestamp,
            int totalProcessed,
            int totalInserted,
            int totalUpdated,
            int totalSkipped,
            int totalErrors,
            long durationMs,
            Map<String, Integer> insertedByEntity,
            List<String> executionLogs,
            Long auditEventId,
            int totalStaged,
            String scope,
            List<ImportUnit> batches
    ) {
        public DataImportResultResponse(String id, String status, String actor, String timestamp, int processed,
                int inserted, int updated, int skipped, int errors, long durationMs, Map<String, Integer> byEntity,
                List<String> logs, Long auditEventId, int staged) {
            this(id, status, actor, timestamp, processed, inserted, updated, skipped, errors, durationMs, byEntity, logs,
                    auditEventId, staged, null, List.of());
        }
    }

    public record DataImportDecisionDto(
            String sheetName,
            int rowNumber,
            String action,
            Map<String, String> fieldOverrides
    ) {}

    public record ImportHistoryItem(
            String id,
            String timestamp,
            String actor,
            String filename,
            String status,
            int recordsInserted,
            int recordsFailed,
            String summary,
            String scope,
            int pendingRecords
    ) {
        public ImportHistoryItem(String id, String timestamp, String actor, String filename, String status, int inserted,
                int failed, String summary) {
            this(id, timestamp, actor, filename, status, inserted, failed, summary, null, 0);
        }
    }

    public record ImportUnit(String companyCode, String status, int totalRows, int insertedRows, int skippedRows,
            int pendingRows, int errorRows, String message) {}

    public record ImportHistoryDetail(String id, String timestamp, String actor, String filename, String status,
            int recordsInserted, int recordsFailed, String summary, String scope, int pendingRecords,
            boolean resumable, List<ImportUnit> batches, List<DataImportDecisionDto> decisions) {}

    public record ImportBranch(UUID branchId, String code, String name) {}
    public record ImportCompany(UUID organizationId, String code, String name, List<ImportBranch> branches) {}
    public record ImportScopes(String defaultScope, List<String> scopes, List<ImportCompany> companies) {}
}
