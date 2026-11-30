package com.gymvip.features.media.application;

import com.gymvip.entity.Account;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.features.reporting.application.AuditService;
import com.gymvip.features.support.application.SupportTicketService;
import com.gymvip.security.StaffAccessPolicy;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import java.util.*;

@Service
public class ManagedImageService {
    private final JdbcTemplate jdbc;
    private final TenantScopeResolver scopes;
    private final SupportTicketService tickets;
    private final AuditService audit;
    public ManagedImageService(JdbcTemplate jdbc, TenantScopeResolver scopes, SupportTicketService tickets, AuditService audit) {
        this.jdbc=jdbc; this.scopes=scopes; this.tickets=tickets; this.audit=audit;
    }
    public record Content(byte[] bytes, String type) {}
    private Account actor(String email) {
        var account=scopes.resolveActorByEmail(email);
        if (!"ACTIVO".equals(account.getStatus()) || account.isMustChangePassword()) throw StaffAccessPolicy.denied();
        return account;
    }
    private ImageUploadPolicy.Image image(MultipartFile file, int maximum) {
        if(file==null || file.getSize()>maximum) throw new IllegalArgumentException("La imagen supera el tamaño permitido.");
        try { return ImageUploadPolicy.normalize(file.getBytes(),file.getContentType(),maximum); }
        catch(java.io.IOException e) { throw new IllegalArgumentException("No se pudo leer el archivo."); }
    }
    private UUID commercialScope(Account actor, UUID requested) {
        if(!actor.getRoles().stream().anyMatch(Set.of("SUPER_ADMIN","ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE")::contains)) throw StaffAccessPolicy.denied();
        UUID org=scopes.operationalScopeForActor(actor,requested,null).organizationId();
        // Serializes quota checks and concurrent uploads for this organization.
        if(jdbc.queryForList("SELECT id FROM organizations WHERE id=? FOR UPDATE",org).isEmpty()) throw StaffAccessPolicy.denied();
        return org;
    }
    @Transactional
    public Map<String,Object> avatar(String email,MultipartFile file) {
        var actor=actor(email); var image=image(file,2*1024*1024); UUID id=UUID.randomUUID();
        jdbc.queryForList("SELECT id FROM accounts WHERE id=? FOR UPDATE",actor.getId());
        jdbc.update("DELETE FROM managed_images WHERE purpose='AVATAR' AND account_id=?",actor.getId());
        insert(id,"AVATAR",actor.getId(),null,null,null,image);
        jdbc.update("UPDATE accounts SET avatar_url='/api/v1/auth/me/avatar',updated_at=CURRENT_TIMESTAMP WHERE id=?",actor.getId());
        audit.recordEvent(email,"UPDATE_AVATAR","Account",actor.getId().toString(),"Foto de perfil actualizada");
        return Map.of("avatarUrl","/api/v1/auth/me/avatar");
    }
    @Transactional(readOnly=true)
    public Content ownAvatar(String email) {
        UUID owner=actor(email).getId();
        return content(jdbc.queryForList("SELECT image_bytes,content_type FROM managed_images WHERE purpose='AVATAR' AND account_id=?",owner));
    }
    @Transactional
    public Map<String,Object> commercial(String email,UUID selected,MultipartFile file) {
        var actor=actor(email); UUID org=commercialScope(actor,selected);
        var image=image(file,5*1024*1024);
        long total=jdbc.queryForObject("SELECT COALESCE(SUM(size_bytes),0) FROM managed_images WHERE purpose='COMMERCIAL' AND organization_id=?",Long.class,org);
        if(total+image.bytes().length>50L*1024*1024) throw new ConflictException("Elimina imágenes no utilizadas para liberar el límite de 50 MiB de la empresa.");
        UUID id=UUID.randomUUID(); insert(id,"COMMERCIAL",actor.getId(),org,null,null,image);
        audit.recordEvent(email,"UPLOAD_COMMERCIAL_IMAGE","Organization",org.toString(),"Imagen comercial registrada");
        return Map.of("id",id,"url","/api/v1/public/media/"+id,"contentType",image.contentType(),"sizeBytes",image.bytes().length);
    }
    @Transactional(readOnly=true)
    public Content commercialPreview(String email,UUID org,UUID id) {
        var actor=actor(email);
        UUID scope=scopes.operationalScopeForActor(actor,org,null).organizationId();
        if(!actor.getRoles().stream().anyMatch(Set.of("SUPER_ADMIN","ADMIN","ADMIN_EMPRESA","GERENTE_GENERAL","GERENTE")::contains)) throw StaffAccessPolicy.denied();
        return content(jdbc.queryForList("SELECT image_bytes,content_type FROM managed_images WHERE id=? AND purpose='COMMERCIAL' AND organization_id=?",id,scope));
    }
    @Transactional(readOnly=true)
    public Content published(UUID id) {
        return content(jdbc.queryForList("""
            SELECT m.image_bytes,m.content_type FROM managed_images m
            JOIN organizations o ON o.id=m.organization_id AND o.is_published AND o.status='ACTIVO'
            JOIN organization_commercial_profiles p ON p.organization_id=o.id AND p.publish_status='PUBLICADO'
            WHERE m.id=? AND m.purpose='COMMERCIAL' AND (
              EXISTS(SELECT 1 FROM jsonb_array_elements_text(p.gallery_urls_json::jsonb) u WHERE u='/api/v1/public/media/'||m.id::text)
              OR EXISTS(SELECT 1 FROM jsonb_array_elements(p.services_json::jsonb) s WHERE s->>'imageUrl'='/api/v1/public/media/'||m.id::text))
            """,id));
    }
    @Transactional
    public Map<String,Object> attach(String email,UUID ticket,UUID requestId,MultipartFile file) {
        var actor=actor(email); var detail=tickets.detail(email,ticket);
        if(requestId==null) throw new IllegalArgumentException("Indica el identificador del archivo.");
        jdbc.queryForList("SELECT id FROM platform_support_tickets WHERE id=? FOR UPDATE",ticket);
        var image=image(file,5*1024*1024);
        var previous=jdbc.queryForList("SELECT id,content_hash FROM managed_images WHERE ticket_id=? AND request_id=?",ticket,requestId);
        if(!previous.isEmpty()) {
            if(!hash(image.bytes()).equals(previous.getFirst().get("content_hash"))) throw new ConflictException("El identificador ya corresponde a otro archivo.");
            return Map.of("id",previous.getFirst().get("id"));
        }
        if(jdbc.queryForObject("SELECT count(*) FROM managed_images WHERE ticket_id=?",Integer.class,ticket)>=5) throw new ConflictException("Cada solicitud admite hasta cinco imágenes.");
        @SuppressWarnings("unchecked") var row=(Map<String,Object>)detail.get("ticket");
        UUID id=UUID.randomUUID(); insert(id,"SUPPORT",actor.getId(),(UUID)row.get("organizationId"),ticket,requestId,image);
        jdbc.update("UPDATE platform_support_tickets SET updated_at=NOW() WHERE id=?",ticket);
        audit.recordEvent(email,"ATTACH_SUPPORT_IMAGE","SupportTicket",ticket.toString(),"Captura adjuntada");
        return Map.of("id",id,"contentType",image.contentType(),"sizeBytes",image.bytes().length);
    }
    @Transactional(readOnly=true)
    public Content attachment(String email,UUID ticket,UUID id) {
        tickets.detail(email,ticket);
        return content(jdbc.queryForList("SELECT image_bytes,content_type FROM managed_images WHERE id=? AND ticket_id=? AND purpose='SUPPORT'",id,ticket));
    }
    private void insert(UUID id,String purpose,UUID owner,UUID org,UUID ticket,UUID request,ImageUploadPolicy.Image image) {
        jdbc.update("INSERT INTO managed_images(id,purpose,account_id,organization_id,ticket_id,request_id,file_name,content_type,size_bytes,content_hash,image_bytes) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
            id,purpose,owner,org,ticket,request,"imagen."+(image.contentType().equals("image/png")?"png":"jpg"),image.contentType(),image.bytes().length,hash(image.bytes()),image.bytes());
    }
    private Content content(List<Map<String,Object>> rows) {
        if(rows.isEmpty()) throw new ResourceNotFoundException("Imagen no disponible.");
        return new Content((byte[])rows.getFirst().get("image_bytes"),(String)rows.getFirst().get("content_type"));
    }
    private static String hash(byte[] data) {
        try { return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(data)); }
        catch(java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
