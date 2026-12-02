package com.gymvip.service;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class AffiliationNoticeIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired AffiliationNoticeService notices;
    String account(String role){
        UUID id=UUID.randomUUID();String email=id+"@example.test";
        jdbc.update("INSERT INTO accounts(id,email,password_hash,status) VALUES (?,?,?,'ACTIVO')",id,email,"unused-test-only");
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)",id,role);return email;
    }
    @Test void sameApplicationHasConsistentListCountReadArchiveAndNewStatusAcrossClients(){
        String admin=account("SUPER_ADMIN"),enterprise=account("ADMIN_EMPRESA");
        long before=notices.unreadCount(admin);
        UUID request=UUID.randomUUID();String business="Afiliación QA "+request;
        jdbc.update("""
            INSERT INTO organization_requests(id,tracking_code,business_name,ruc,city,district,contact_name,contact_email,contact_phone,
                branches_count,estimated_members,requested_plan_code,status,legal_accepted,legal_version)
            VALUES (?,?,?,'20100070970','Lima','Lima','Contacto QA','contact@example.test','+51999999999',1,100,'PRO','RECIBIDA',true,'qa')
            """,request,"GYM-"+request.toString().replace("-","").substring(0,28).toUpperCase(),business);
        var item=notices.list(admin,false).stream().filter(n->n.message().startsWith(business)).findFirst().orElseThrow();
        assertEquals(before+1,notices.unreadCount(admin));
        assertTrue(notices.list(enterprise,false).isEmpty());assertEquals(0,notices.unreadCount(enterprise));
        assertThrows(com.gymvip.exception.ResourceNotFoundException.class,()->notices.markRead(enterprise,item.id()));
        notices.markRead(admin,item.id());assertEquals(before,notices.unreadCount(admin));
        notices.archive(admin,item.id());
        assertTrue(notices.list(admin,false).stream().noneMatch(n->n.id().equals(item.id())));
        assertTrue(notices.list(admin,true).stream().anyMatch(n->n.id().equals(item.id())));
        jdbc.update("UPDATE organization_requests SET status='RECHAZADA',updated_at_utc=updated_at_utc+INTERVAL '1 microsecond' WHERE id=?",request);
        assertEquals(before+1,notices.unreadCount(admin));
        var changed=notices.list(admin,false).stream().filter(n->n.message().startsWith(business)).findFirst().orElseThrow();
        assertNotEquals(item.id(),changed.id());assertTrue(changed.message().endsWith("RECHAZADA"));
    }
}
