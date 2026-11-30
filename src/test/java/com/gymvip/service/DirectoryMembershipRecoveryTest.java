package com.gymvip.service;

import com.gymvip.entity.Account;
import com.gymvip.features.memberships.application.DirectoryMembershipService;
import com.gymvip.features.memberships.application.MembershipPaymentLinkService;
import com.gymvip.features.reporting.application.AuditService;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DirectoryMembershipRecoveryTest {
    @SuppressWarnings("unchecked")
    @Test void expiredAttemptCanBeReplacedWithoutCreatingAnotherIdentity() {
        var jdbc=mock(JdbcTemplate.class);
        var scope=mock(TenantScopeResolver.class);
        var links=mock(MembershipPaymentLinkService.class);
        var actor=mock(Account.class);
        UUID account=UUID.randomUUID(),org=UUID.randomUUID(),branch=UUID.randomUUID(),plan=UUID.randomUUID(),version=UUID.randomUUID();
        UUID client=UUID.randomUUID(),oldIntent=UUID.randomUUID(),oldLink=UUID.randomUUID(),newLink=UUID.randomUUID();
        when(scope.resolveActorByEmail("member@example.test")).thenReturn(actor);
        when(actor.getId()).thenReturn(account);
        when(actor.getRoles()).thenReturn(Set.of("CLIENTE"));
        when(actor.getStatus()).thenReturn("ACTIVO");
        when(actor.isDirectoryOnly()).thenReturn(true);
        when(links.available()).thenReturn(true);
        when(links.status(oldLink)).thenReturn(new MembershipPaymentLinkService.LinkStatus(oldLink,client,BigDecimal.TEN,"EXPIRED","https://pago.culqi.com/old",Instant.EPOCH,null));
        when(links.create(any(),anyString())).thenReturn(new MembershipPaymentLinkService.LinkStatus(newLink,client,BigDecimal.TEN,"PENDING","https://pago.culqi.com/new",Instant.now().plusSeconds(3600),null));
        when(jdbc.query(anyString(),any(RowMapper.class),any(Object[].class))).thenReturn(List.of(new DirectoryMembershipService.PlanChoice(plan,"Plan",BigDecimal.TEN,30,"Beneficios","Condiciones",version)));
        when(jdbc.queryForList(anyString(),any(Object[].class))).thenAnswer(call->{
            String sql=call.getArgument(0);
            if(sql.contains("SELECT id,account_id")) return List.of();
            if(sql.contains("FROM branches b JOIN organizations")) return List.of(Map.of("organization_id",org));
            if(sql.contains("SELECT payment_link_id,activated_at")) return List.of(Map.of("payment_link_id",oldLink));
            if(sql.contains("FROM directory_membership_intents WHERE account_id")) return List.of(Map.of("id",oldIntent,"branch_id",branch,"plan_id",plan,"plan_version_id",version,"client_id",client,"payment_link_id",oldLink));
            if(sql.contains("FROM clients WHERE account_id")) return List.of(Map.of("id",client));
            if(sql.contains("FROM member_identities")) return List.of(Map.of("terms_version","v2.1"));
            return List.of();
        });
        when(jdbc.queryForObject(contains("directory_membership_intents"),eq(Boolean.class),any(Object[].class))).thenReturn(true);
        when(jdbc.update(anyString(),any(Object[].class))).thenReturn(1);
        var service=new DirectoryMembershipService(jdbc,scope,links,mock(AuditService.class));
        var result=service.create("member@example.test",new DirectoryMembershipService.Create(UUID.randomUUID(),branch,plan,version,true));
        assertNotEquals(oldIntent,result.id());
        assertEquals("PENDING",result.status());
        verify(links).create(argThat(r->r.clientId().equals(client)),eq("member@example.test"));
        verify(jdbc,never()).update(contains("INSERT INTO clients"),any(Object[].class));
        verify(jdbc,never()).update(contains("INSERT INTO documents"),any(Object[].class));
    }
    @Test void pollingLocksAccountBeforeExpiringLinkAndClosingIntent() {
        var jdbc=mock(JdbcTemplate.class);
        var scope=mock(TenantScopeResolver.class);
        var links=mock(MembershipPaymentLinkService.class);
        var actor=mock(Account.class);
        UUID account=UUID.randomUUID(),intent=UUID.randomUUID(),link=UUID.randomUUID();
        when(actor.getId()).thenReturn(account);
        when(scope.resolveActorByEmail("member@example.test")).thenReturn(actor);
        when(jdbc.queryForList(contains("SELECT payment_link_id,activated_at"),eq(intent),eq(account)))
            .thenReturn(List.of(Map.of("payment_link_id",link)));
        when(links.status(link)).thenReturn(new MembershipPaymentLinkService.LinkStatus(link,UUID.randomUUID(),
            BigDecimal.TEN,"EXPIRED",null,Instant.EPOCH,null));
        var service=new DirectoryMembershipService(jdbc,scope,links,mock(AuditService.class));
        service.status("member@example.test",intent);
        var order=inOrder(jdbc,links);
        order.verify(jdbc).queryForList("SELECT id FROM accounts WHERE id=? FOR UPDATE",account);
        order.verify(jdbc).queryForList(contains("SELECT payment_link_id,activated_at"),eq(intent),eq(account));
        order.verify(links).status(link);
        order.verify(jdbc).update(contains("UPDATE directory_membership_intents"),eq("EXPIRED"),eq(intent));
    }

}
