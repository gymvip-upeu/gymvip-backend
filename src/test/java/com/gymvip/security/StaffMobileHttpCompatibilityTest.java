package com.gymvip.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class StaffMobileHttpCompatibilityTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired com.gymvip.features.attendance.application.AttendanceTerminalService terminals;
    UUID org=UUID.randomUUID(),a=UUID.randomUUID(),b=UUID.randomUUID(),client;
    String member,operator,platform;

    @BeforeEach void fixture() {
        jdbc.update("INSERT INTO organizations(id,code,name) VALUES (?,?,?)",org,org.toString(),"HTTP compatibility");
        for(var branch:List.of(a,b))jdbc.update("INSERT INTO branches(id,organization_id,code,name) VALUES (?,?,?,?)",branch,org,branch.toString(),"Sede HTTP");
        client=account(a,"CLIENTE");member=client+"@example.test";
        jdbc.update("INSERT INTO clients(id,first_name,last_name,birth_date,member_code,account_id,branch_id) VALUES (?,'Socio','HTTP',DATE '1995-01-01',?,?,?)",client,"HTTP-"+client.toString().substring(0,8),client,a);
        operator=account(a,"RECEPCION")+"@example.test";
        platform=account(a,"SUPER_ADMIN")+"@example.test";
    }
    UUID account(UUID branch,String role) {
        UUID id=UUID.randomUUID();
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,primary_branch_id) VALUES (?,?,?,?,?)",id,id+"@example.test","unused",org,branch);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)",id,role);return id;
    }
    RequestPostProcessor actor(String email,String role) {
        var authorities=new ArrayList<org.springframework.security.core.GrantedAuthority>();
        authorities.add(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_"+role));
        PermissionCatalog.resolvePermissions(Set.of(role)).forEach(p->authorities.add(new org.springframework.security.core.authority.SimpleGrantedAuthority(p)));
        return user(email).authorities(authorities.toArray(org.springframework.security.core.GrantedAuthority[]::new));
    }
    UUID order(UUID branch) {
        UUID id=UUID.randomUUID();
        jdbc.update("INSERT INTO supplement_orders(id,order_number,client_id,account_id,branch_id,subtotal_pen,total_pen) VALUES (?,?,?,?,?,10,10)",id,"HTTP-"+id.toString().substring(0,8),client,client,branch);
        return id;
    }
    UUID terminal(UUID branch) {
        UUID id=terminals.createTerminal(new com.gymvip.features.attendance.dto.AttendanceDtos.TerminalCreateRequest("HTTP Terminal",branch),operator).id();
        terminals.activateTerminal(id,operator);return id;
    }

    @Test void planRequestContractMatchesMobileAndDoesNotActivateMembership() throws Exception {
        UUID plan=UUID.randomUUID();
        jdbc.update("INSERT INTO plans(id,name,duration_days,price_pen,status,organization_id) VALUES (?,'Plan HTTP',30,120,'ACTIVO',?)",plan,org);
        var auth=actor(member,"CLIENTE");
        mvc.perform(get("/api/v1/member-app/plan-requests/current").with(auth)).andExpect(status().isNoContent());
        var response=mvc.perform(post("/api/v1/member-app/plan-requests").with(auth).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("planId",plan)))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var body=json.readTree(response);
        assertTrue(body.get("requestedAt").isTextual(),"El cliente movil espera una fecha textual");
        assertEquals("PENDIENTE",body.get("status").asText());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM memberships WHERE client_id=?",Integer.class,client));
        mvc.perform(get("/api/v1/membership-plan-requests").with(actor(operator,"RECEPCION"))).andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(body.get("id").asText()));
    }

    @Test void platformOrderRouteAcceptsCompanyContextAndReceptionCannotChangeBranch() throws Exception {
        UUID id=order(a);
        mvc.perform(get("/api/v1/admin/orders").with(actor(platform,"SUPER_ADMIN"))
                .param("organizationId",org.toString()).param("branchId",a.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(id.toString()));
        mvc.perform(get("/api/v1/admin/orders").with(actor(operator,"RECEPCION")).param("branchId",b.toString())).andExpect(status().isForbidden());
    }

    @Test void memberPlanListShowsOnlyTheMembersCompany() throws Exception {
        UUID own=UUID.randomUUID(),foreign=UUID.randomUUID();
        jdbc.update("INSERT INTO plans(id,name,duration_days,price_pen,status,organization_id) VALUES (?,'Plan propio HTTP',30,120,'ACTIVO',?)",own,org);
        jdbc.update("INSERT INTO plans(id,name,duration_days,price_pen,status,organization_id) VALUES (?,'Plan ajeno HTTP',30,120,'ACTIVO',?)",foreign,TenantScopeResolver.DEFAULT_ORG_ID);
        var raw=mvc.perform(get("/api/v1/member-app/plans").with(actor(member,"CLIENTE"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertTrue(raw.contains(own.toString()));assertFalse(raw.contains(foreign.toString()));
    }

    @Test void receptionRetainsManualCleanupPermissionButCannotCleanAnotherBranch() throws Exception {
        UUID own=order(a),foreign=order(b);
        jdbc.update("UPDATE supplement_orders SET stock_reserved=true,stock_released=false,payment_status='PENDIENTE',reservation_expires_at_utc=CURRENT_TIMESTAMP-INTERVAL '1 hour' WHERE id IN (?,?)",own,foreign);
        mvc.perform(post("/api/v1/admin/orders/cleanup-expired").with(actor(operator,"RECEPCION")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.releasedCount").value(1));
        assertFalse(jdbc.queryForObject("SELECT stock_released FROM supplement_orders WHERE id=?",Boolean.class,foreign));
    }

    @Test void oldChallengeAndQrRoutesUseTheSameTokenFormatAndRemainScoped() throws Exception {
        UUID id=terminal(a);
        mvc.perform(get("/api/v1/attendance/terminals/"+id+"/challenge").with(actor(operator,"RECEPCION")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.challengeToken").isString());
        var raw=mvc.perform(get("/api/v1/attendance/terminals/"+id+"/challenge-qr").with(actor(operator,"RECEPCION")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var matrix=json.readTree(raw).get("matrix");int scale=8,size=matrix.size()*scale;int[] pixels=new int[size*size];
        // The API returns an already cropped, axis-aligned matrix. Decode that
        // format directly; camera detection belongs to physical-device QA.
        // Finder-pattern detection on this synthetic image was random-token flaky.
        for(int y=0;y<size;y++)for(int x=0;x<size;x++)pixels[y*size+x]=matrix.get(y/scale).asText().charAt(x/scale)=='1'?0xff000000:0xffffffff;
        String decoded=new com.google.zxing.MultiFormatReader().decode(new com.google.zxing.BinaryBitmap(
                new com.google.zxing.common.HybridBinarizer(new com.google.zxing.RGBLuminanceSource(size,size,pixels))),
                Map.of(com.google.zxing.DecodeHintType.PURE_BARCODE, true)).getText();
        assertTrue(decoded.startsWith("gymvip:challenge:v1:"+id+":"));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM attendance_terminal_challenges WHERE challenge_token=?",Integer.class,decoded));
        mvc.perform(get("/api/v1/attendance/terminals/"+id+"/challenge-qr").with(actor(platform,"SUPER_ADMIN")).param("organizationId",org.toString())).andExpect(status().isOk());
        UUID foreign=terminal(b);
        mvc.perform(get("/api/v1/attendance/terminals/"+foreign+"/challenge-qr").with(actor(operator,"RECEPCION"))).andExpect(status().isForbidden());
    }
}
