package com.gymvip.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.model.BusinessProfile;
import com.gymvip.model.BusinessType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class BusinessProfileRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public BusinessProfileRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public boolean organizationExists(UUID organizationId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM organizations WHERE id=?)", Boolean.class, organizationId));
    }

    public Optional<BusinessProfile> find(UUID organizationId) {
        return jdbc.query("SELECT primary_business_type,enabled_disciplines_json::text AS disciplines,revision FROM organization_business_profiles WHERE organization_id=?",
                (rs, row) -> new BusinessProfile(organizationId, true, BusinessType.valueOf(rs.getString("primary_business_type")),
                        parse(rs.getString("disciplines")), rs.getLong("revision")), organizationId).stream().findFirst();
    }

    public boolean save(UUID organizationId, BusinessType primary, List<BusinessType> disciplines, long expectedRevision, UUID actorId) {
        String data = encode(disciplines);
        if (expectedRevision == 0) {
            return jdbc.update("""
                    INSERT INTO organization_business_profiles(organization_id,primary_business_type,enabled_disciplines_json,revision,updated_by)
                    VALUES (?,?,CAST(? AS jsonb),1,?) ON CONFLICT(organization_id) DO NOTHING
                    """, organizationId, primary.name(), data, actorId) == 1;
        }
        return jdbc.update("""
                UPDATE organization_business_profiles SET primary_business_type=?,enabled_disciplines_json=CAST(? AS jsonb),
                    revision=revision+1,updated_by=?,updated_at=NOW() WHERE organization_id=? AND revision=?
                """, primary.name(), data, actorId, organizationId, expectedRevision) == 1;
    }

    private List<BusinessType> parse(String data) {
        try { return Arrays.asList(json.readValue(data, BusinessType[].class)); }
        catch (JsonProcessingException invalid) { throw new IllegalStateException("Configuración empresarial inválida."); }
    }

    private String encode(List<BusinessType> disciplines) {
        try { return json.writeValueAsString(disciplines); }
        catch (JsonProcessingException invalid) { throw new IllegalArgumentException("Revisa las actividades seleccionadas."); }
    }
}
