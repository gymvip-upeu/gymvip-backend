package com.gymvip.service;

import com.gymvip.features.organization.application.CommercialChangeService;
import com.gymvip.features.reporting.application.AuditService;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class CommercialChangeIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired TenantScopeResolver scope;
    @Autowired AuditService audit;

    @Test void acceptanceIsScopedVersionedAndNeverAppliesEarly() {
        UUID org=company();
        UUID other=company();
        String platform=account(org,"SUPER_ADMIN");
        String admin=account(org,"ADMIN_EMPRESA");
        String outsider=account(other,"ADMIN_EMPRESA");
        Instant now=Instant.parse("2030-01-01T12:00:00Z");
        var changes=new CommercialChangeService(jdbc,scope,audit,Clock.fixed(now,ZoneOffset.UTC));
        var proposed=changes.propose(platform,new CommercialChangeService.Proposal(org,"Crecimiento de la red",
                "Condiciones completas para las nuevas capacidades y comisión.",new BigDecimal("0.025"),3,10,now.plusSeconds(3600)));
        assertEquals("PROPOSED",proposed.status());
        assertThrows(AccessDeniedException.class,()->changes.accept(outsider,proposed.id(),1,true));
        changes.question(admin,proposed.id(),"¿Podemos ampliar el plazo de inicio?");
        changes.question(admin,proposed.id(),"¿Podemos ampliar el plazo de inicio?");
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM commercial_change_notices WHERE account_id=(SELECT id FROM accounts WHERE email=?)",
                Integer.class,platform));
        assertThrows(com.gymvip.exception.ConflictException.class,()->changes.accept(admin,proposed.id(),2,true));
        assertEquals("ACCEPTED",changes.accept(admin,proposed.id(),1,true).status());
        assertEquals("ACCEPTED",changes.accept(admin,proposed.id(),1,true).status());
        changes.applyAcceptedChanges();
        assertEquals("ACCEPTED",changes.list(admin,null).getFirst().status());
        var due=new CommercialChangeService(jdbc,scope,audit,Clock.fixed(now.plusSeconds(3601),ZoneOffset.UTC));
        due.applyAcceptedChanges();
        assertEquals("APPLIED",due.list(admin,null).getFirst().status());
        assertThrows(AccessDeniedException.class,()->changes.list(outsider,org));
        assertThrows(IllegalArgumentException.class,()->changes.list(platform,null));
    }

    @Test void newVersionSupersedesOnlyAnUnacceptedProposal() {
        UUID org=company();
        String platform=account(org,"SUPER_ADMIN");
        Instant now=Instant.parse("2030-01-01T12:00:00Z");
        var changes=new CommercialChangeService(jdbc,scope,audit,Clock.fixed(now,ZoneOffset.UTC));
        var one=changes.propose(platform,new CommercialChangeService.Proposal(org,"Nueva capacidad de servicio",
                "Condiciones completas para confirmar por la empresa.",new BigDecimal("0.04"),2,5,now.plusSeconds(3600)));
        var two=changes.propose(platform,new CommercialChangeService.Proposal(org,"Corrección de capacidad solicitada",
                "Condiciones revisadas completas para confirmar por la empresa.",new BigDecimal("0.03"),4,8,now.plusSeconds(7200)));
        assertEquals(2,two.version());
        assertEquals("SUPERSEDED",jdbc.queryForObject("SELECT status FROM commercial_changes WHERE id=?",String.class,one.id()));
        assertNull(jdbc.queryForObject("SELECT accepted_at FROM commercial_changes WHERE id=?",Timestamp.class,two.id()));
    }

    private UUID company() {
        UUID id=UUID.randomUUID();
        jdbc.update("INSERT INTO organizations(id,code,name) VALUES (?,?,?)",id,id.toString(),"Empresa de prueba");
        return id;
    }
    private String account(UUID org,String role) {
        UUID id=UUID.randomUUID();
        String email=id+"@example.test";
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id) VALUES (?,?,?,?)",id,email,"unused",org);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)",id,role);
        return email;
    }
}
