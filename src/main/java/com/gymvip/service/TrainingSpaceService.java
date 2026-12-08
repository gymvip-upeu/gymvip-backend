package com.gymvip.service;

import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class TrainingSpaceService {
    public record Space(UUID id, UUID branchId, String code, String name, int capacity, String status, long revision) { }
    private final JdbcTemplate jdbc;
    private final TenantScopeResolver scopes;
    private final AuditService audit;
    private final Clock clock;

    public TrainingSpaceService(JdbcTemplate jdbc, TenantScopeResolver scopes, AuditService audit, Clock clock) {
        this.jdbc = jdbc; this.scopes = scopes; this.audit = audit; this.clock = clock;
    }

    public List<Space> list(Authentication auth, UUID organization, UUID branch) {
        UUID selected = branch(auth, organization, branch);
        return jdbc.query("SELECT id,branch_id,code,name,capacity,status,revision FROM training_spaces WHERE branch_id=? ORDER BY name,id",
                (rs, row) -> new Space(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getInt(5), rs.getString(6), rs.getLong(7)), selected);
    }

    @Transactional
    public Space create(Authentication auth, UUID organization, UUID branch, String name, int capacity) {
        UUID selected = branch(auth, organization, branch);
        String normalized = validate(name, capacity);
        checkBranchCapacity(selected, capacity);
        UUID id = UUID.randomUUID();
        String code = "ESP-" + UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase(java.util.Locale.ROOT);
        try {
            jdbc.update("INSERT INTO training_spaces(id,branch_id,code,name,capacity,status,revision) VALUES(?,?,?,?,?,'ACTIVO',1)", id, selected, code, normalized, capacity);
        } catch (DuplicateKeyException duplicate) { throw new ConflictException("Ya existe un espacio con ese nombre o código. Actualiza el listado antes de repetir el alta."); }
        audit.recordEvent(auth.getName(), "CREATE_TRAINING_SPACE", "TrainingSpace", id.toString(), "Sede=" + selected + "; código=" + code);
        return new Space(id, selected, code, normalized, capacity, "ACTIVO", 1);
    }

    @Transactional
    public Space update(Authentication auth, UUID organization, UUID branch, UUID id, String name, int capacity, String status, long revision) {
        UUID selected = branch(auth, organization, branch);
        String normalized = validate(name, capacity);
        if (!Set.of("ACTIVO", "INACTIVO").contains(status) || revision < 1 || revision == Long.MAX_VALUE) throw new IllegalArgumentException("Revisa el estado y actualiza la versión del espacio.");
        Long current = jdbc.query("SELECT revision FROM training_spaces WHERE id=? AND branch_id=? FOR UPDATE", (rs, row) -> rs.getLong(1), id, selected)
                .stream().findFirst().orElseThrow(() -> new ResourceNotFoundException("Espacio no encontrado en esta sede."));
        if (current != revision) throw new ConflictException("El espacio cambió. Actualiza antes de guardar.");
        checkBranchCapacity(selected, capacity);
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneId.of("America/Lima"));
        boolean conflicts = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM gym_classes WHERE space_id=? AND status='PROGRAMADA'
                    AND starts_at + duration_minutes * INTERVAL '1 minute' > ? AND (?='INACTIVO' OR capacity>?))
                """, Boolean.class, id, now, status, capacity));
        if (conflicts) throw new ConflictException("El espacio tiene clases pendientes o en curso incompatibles con ese cambio. Reprograma las clases primero.");
        try {
            jdbc.update("UPDATE training_spaces SET name=?,capacity=?,status=?,revision=revision+1,updated_at=NOW() WHERE id=? AND branch_id=?", normalized, capacity, status, id, selected);
        } catch (DuplicateKeyException duplicate) { throw new ConflictException("Ya existe un espacio con ese nombre en esta sede."); }
        audit.recordEvent(auth.getName(), "UPDATE_TRAINING_SPACE", "TrainingSpace", id.toString(), "Sede=" + selected + "; estado=" + status + "; revisión=" + (revision + 1));
        return list(auth, organization, selected).stream().filter(space -> id.equals(space.id())).findFirst().orElseThrow();
    }

    private UUID branch(Authentication auth, UUID organization, UUID branch) {
        var scope = scopes.operationalScope(auth, organization, branch);
        if (scope.branchId() == null) throw new IllegalArgumentException("Selecciona una sede para gestionar sus espacios.");
        return scope.branchId();
    }

    private String validate(String name, int capacity) {
        if (name == null || name.isBlank() || name.trim().length() > 100 || capacity < 1 || capacity > 1000) {
            throw new IllegalArgumentException("Indica un nombre de hasta100 caracteres y un aforo entero entre1 y1000.");
        }
        return name.trim();
    }

    private void checkBranchCapacity(UUID branch, int capacity) {
        Integer maximum = jdbc.queryForObject("SELECT capacity FROM branches WHERE id=?", Integer.class, branch);
        if (maximum != null && maximum > 0 && capacity > maximum) throw new IllegalArgumentException("El aforo del espacio no puede superar el aforo de la sede.");
    }
}
