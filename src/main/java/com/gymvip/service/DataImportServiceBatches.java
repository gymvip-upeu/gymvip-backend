package com.gymvip.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.dto.DataImportDtos.DataImportDecisionDto;
import com.gymvip.entity.Account;
import com.gymvip.model.DataImportPolicy.Scope;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class DataImportServiceBatches {
    enum Outcome { CREATED, EXISTING, EXCLUDED, STAGED, APPROVED }

    record Unit(String company, String status, int total, int pending, int errors, int attempts, Map<String, Outcome> outcomes) {
        int inserted() { return count(Outcome.CREATED); }
        int skipped() { return count(Outcome.EXISTING) + count(Outcome.EXCLUDED) + count(Outcome.APPROVED); }
        private int count(Outcome outcome) { return (int) outcomes.values().stream().filter(outcome::equals).count(); }
    }

    record Batch(UUID id, UUID actorId, String actor, String filename, String timestamp, String status, int inserted, int errors,
                 int pending, String summary, String lastPreviewHash, List<DataImportDecisionDto> decisions, boolean claimed) {}

    private static final String FIELDS =
            "id,actor_id,actor_email,filename,created_at,status,inserted_count,error_count,staged_count,summary,last_preview_hash,decisions,"
            + "(active_attempt IS NOT NULL AND claim_expires_at>now()) AS claimed";
    private static final String SCOPE_FILTER = "organization_id IS NOT DISTINCT FROM CAST(? AS uuid)"
            + " AND branch_id IS NOT DISTINCT FROM CAST(? AS uuid)";

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    DataImportServiceBatches(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    Batch find(UUID actorId, String identity) {
        return find(actorId, identity, false);
    }

    Batch find(UUID actorId, String identity, boolean lock) {
        return jdbc.query("SELECT " + FIELDS + " FROM data_import_batches WHERE actor_id=? AND file_hash=? AND import_scope IS NOT NULL"
                        + (lock ? " FOR UPDATE" : ""),
                this::readBatch, actorId, identity).stream().findFirst().orElse(null);
    }

    List<Batch> history(Scope scope) {
        return jdbc.query("SELECT " + FIELDS + " FROM data_import_batches WHERE " + SCOPE_FILTER
                + " ORDER BY created_at DESC LIMIT 50", this::readBatch, scope.organizationId(), scope.branchId());
    }

    Batch detail(Scope scope, UUID id) {
        return jdbc.query("SELECT " + FIELDS + " FROM data_import_batches WHERE id=? AND " + SCOPE_FILTER,
                this::readBatch, id, scope.organizationId(), scope.branchId()).stream().findFirst().orElse(null);
    }

    private Batch readBatch(ResultSet rs, int index) throws SQLException {
        return new Batch(rs.getObject("id", UUID.class), rs.getObject("actor_id", UUID.class), rs.getString("actor_email"), rs.getString("filename"),
                rs.getTimestamp("created_at").toLocalDateTime().toString(), rs.getString("status"),
                rs.getInt("inserted_count"), rs.getInt("error_count"), rs.getInt("staged_count"), rs.getString("summary"),
                rs.getString("last_preview_hash"), read(rs.getString("decisions"), new TypeReference<>() {}), rs.getBoolean("claimed"));
    }

    Map<String, Unit> units(UUID batchId) {
        var result = new LinkedHashMap<String, Unit>();
        jdbc.query("SELECT * FROM data_import_units WHERE batch_id=? ORDER BY company_code", rs -> {
            var unit = new Unit(rs.getString("company_code"), rs.getString("status"), rs.getInt("total_rows"),
                    rs.getInt("pending_rows"), rs.getInt("error_rows"), rs.getInt("attempts"),
                    read(rs.getString("row_outcomes"), new TypeReference<>() {}));
            result.put(unit.company(), unit);
        }, batchId);
        return result;
    }

    void lock(String key) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {}, key);
    }

    void create(UUID id, Account actor, Scope scope, String kind, String filename, String identity,
                List<DataImportDecisionDto> decisions, Map<String, Integer> rowCounts) {
        jdbc.update("""
                INSERT INTO data_import_batches(id,actor_id,actor_email,organization_id,branch_id,filename,file_hash,import_scope,
                    decisions,status,summary,staged_count)
                VALUES (?,?,?,?,?,?,?,?,CAST(? AS jsonb),'PROCESSING','Confirmación recibida; lotes por procesar.',?)
                """, id, actor.getId(), actor.getEmail(), scope.organizationId(), scope.branchId(), filename, identity,
                kind, json(decisions), rowCounts.values().stream().mapToInt(Integer::intValue).sum());
        rowCounts.forEach((code, count) -> jdbc.update("""
                INSERT INTO data_import_units(batch_id,company_code,status,total_rows,pending_rows)
                VALUES (?,?,'QUEUED',?,?)
                """, id, code, count, count));
    }

    boolean claim(UUID batchId, UUID attempt) {
        return jdbc.update("""
                UPDATE data_import_batches SET active_attempt=?, claim_expires_at=now()+interval '5 minutes'
                WHERE id=? AND (active_attempt IS NULL OR claim_expires_at<=now())
                """, attempt, batchId) == 1;
    }

    void renew(UUID batchId, UUID attempt) {
        if (jdbc.update("UPDATE data_import_batches SET claim_expires_at=now()+interval '5 minutes' WHERE id=? AND active_attempt=?",
                batchId, attempt) != 1) throw new IllegalStateException("La confirmación perdió la reserva del lote.");
    }

    void save(UUID batchId, Unit unit) {
        jdbc.update("""
                UPDATE data_import_units SET status=?,pending_rows=?,error_rows=?,attempts=?,row_outcomes=CAST(? AS jsonb)
                WHERE batch_id=? AND company_code=?
                """, unit.status(), unit.pending(), unit.errors(), unit.attempts(), json(unit.outcomes()), batchId, unit.company());
    }

    void refresh(UUID batchId, String status, int inserted, int skipped, int pending, int errors, String summary) {
        jdbc.update("""
                UPDATE data_import_batches SET status=?,inserted_count=?,skipped_count=?,staged_count=?,error_count=?,summary=?
                WHERE id=?
                """, status, inserted, skipped, pending, errors, summary, batchId);
    }

    void finish(UUID batchId, UUID attempt, String previewHash) {
        jdbc.update("""
                UPDATE data_import_batches SET last_preview_hash=?,active_attempt=NULL,claim_expires_at=NULL
                WHERE id=? AND active_attempt=?
                """, previewHash, batchId, attempt);
    }

    private String json(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (JsonProcessingException invalid) { throw new IllegalStateException("No se pudo registrar el resultado del lote.", invalid); }
    }

    private <T> T read(String json, TypeReference<T> type) {
        try { return mapper.readValue(json, type); }
        catch (JsonProcessingException invalid) { throw new IllegalStateException("El historial del lote no es legible.", invalid); }
    }
}
