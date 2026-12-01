package com.gymvip.service;

import com.gymvip.model.PrivacyRequestPolicy;

import com.gymvip.exception.ConflictException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

@Service
public class PrivacyRequestService {
    private final JdbcTemplate jdbc;
    public PrivacyRequestService(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    public record Receipt(UUID trackingCode, String status) {}
    public record Case(UUID id, String fullName, String email, String reason, String status,
                       String verificationReference, String responseReference, int version, String createdAt) {}
    private Receipt receipt(Map<String,Object> row) {
        return new Receipt((UUID)row.get("tracking_code"), (String)row.get("status"));
    }
    @Transactional
    public Receipt submit(UUID requestId, String name, String email, String reason) {
        String normalizedEmail = email.trim().toLowerCase(Locale.ROOT);
        String normalizedName = name.trim(), normalizedReason = reason == null ? "" : reason.trim();
        jdbc.update("INSERT INTO privacy_requests(id,request_id,tracking_code,full_name,email,reason) VALUES (?,?,?,?,?,?) ON CONFLICT(request_id) DO NOTHING",
            UUID.randomUUID(), requestId, UUID.randomUUID(), normalizedName, normalizedEmail, normalizedReason);
        var row = jdbc.queryForMap("SELECT tracking_code,status,full_name,email,reason FROM privacy_requests WHERE request_id=?", requestId);
        if (!normalizedName.equals(row.get("full_name")) || !normalizedEmail.equals(row.get("email")) || !normalizedReason.equals(row.get("reason")))
            throw new ConflictException("La solicitud ya fue enviada con otros datos. Revise su constancia.");
        return receipt(row);
    }
    public Optional<Receipt> status(UUID tracking, String email) {
        return jdbc.queryForList("SELECT tracking_code,status FROM privacy_requests WHERE tracking_code=? AND email=?",
            tracking, email.trim().toLowerCase(Locale.ROOT)).stream().findFirst().map(this::receipt);
    }
    public List<Case> list(String status, int page, int size) {
        if (status != null && !PrivacyRequestPolicy.STATES.contains(status)) throw new IllegalArgumentException("Estado inválido");
        if (page < 0 || page > 10000 || size < 1 || size > 100) throw new IllegalArgumentException("Paginación inválida");
        return jdbc.query("SELECT * FROM privacy_requests WHERE (CAST(? AS VARCHAR) IS NULL OR status=?) ORDER BY created_at DESC,id LIMIT ? OFFSET ?",
            (rs,n) -> new Case(rs.getObject("id",UUID.class),rs.getString("full_name"),rs.getString("email"),rs.getString("reason"),rs.getString("status"),rs.getString("verification_reference"),rs.getString("response_reference"),rs.getInt("version"),rs.getTimestamp("created_at").toInstant().toString()),
            status,status,size,page*size);
    }
    @Transactional
    public void review(UUID id, int version, String next, String verification, String response, String actor) {
        var rows=jdbc.queryForList("SELECT status,version FROM privacy_requests WHERE id=? FOR UPDATE",id);
        if(rows.isEmpty()) throw new IllegalArgumentException("Solicitud no encontrada");
        var row=rows.getFirst();
        if(((Number)row.get("version")).intValue()!=version) throw new ConflictException("La solicitud cambió. Actualice la bandeja.");
        String current=(String)row.get("status");
        PrivacyRequestPolicy.check(current,next,verification,response);
        jdbc.update("UPDATE privacy_requests SET status=?,verification_reference=?,response_reference=?,version=version+1,updated_at=CURRENT_TIMESTAMP WHERE id=?",
            next,verification.trim(),response.trim(),id);
        jdbc.update("INSERT INTO privacy_request_events(id,request_id,actor_email,previous_status,next_status,verification_reference,response_reference) VALUES (?,?,?,?,?,?,?)",
            UUID.randomUUID(),id,actor,current,next,verification.trim(),response.trim());
    }
}
