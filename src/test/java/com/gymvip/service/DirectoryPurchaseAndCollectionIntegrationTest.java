package com.gymvip.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.features.memberships.application.DirectoryMembershipService;
import com.gymvip.features.memberships.application.MembershipPaymentLinkService;
import com.gymvip.features.payments.application.CommissionCollectionService;
import com.gymvip.features.payments.application.CulqiClient;
import com.gymvip.features.payments.application.MembershipFinancialService;
import com.gymvip.saas.repository.SaasPlatformRepository;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Real PostgreSQL in CI only; all provider calls are local mocks. */
@SpringBootTest
@Transactional
class DirectoryPurchaseAndCollectionIntegrationTest {
    @Autowired DirectoryMembershipService directory;
    @Autowired MembershipPaymentLinkService links;
    @Autowired com.gymvip.features.memberships.application.MembershipService memberships;
    @Autowired MembershipFinancialService financials;
    @Autowired CommissionCollectionService collections;
    @Autowired SaasPlatformRepository platform;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @MockitoBean CulqiClient provider;
    private final UUID org=TenantScopeResolver.DEFAULT_ORG_ID;
    private final UUID branch=TenantScopeResolver.DEFAULT_BRANCH_ID;
    private UUID plan;
    private String member;

    @BeforeEach void fixtures() throws Exception {
        jdbc.update("UPDATE organizations SET status='ACTIVO',is_published=TRUE WHERE id=?",org);
        jdbc.update("UPDATE branches SET status='ACTIVO',is_published=TRUE WHERE id=?",branch);
        jdbc.update("UPDATE saas_licenses SET status='ACTIVA',expires_at=CURRENT_DATE+30 WHERE organization_id=?",org);
        jdbc.update("INSERT INTO organization_commercial_profiles(organization_id,publish_status) VALUES (?,'PUBLICADO') ON CONFLICT(organization_id) DO UPDATE SET publish_status='PUBLICADO'",org);
        plan=UUID.randomUUID();
        String name="Plan aislado "+plan;
        jdbc.update("INSERT INTO plans(id,name,duration_days,price_pen,organization_id,conditions) VALUES (?,?,30,100,?,'Horario regular y acceso personal')",plan,name,org);
        jdbc.update("INSERT INTO plan_versions(id,plan_id,version_number,name,duration_days,price_pen,conditions) VALUES (?,?,1,?,30,100,'Horario regular y acceso personal')",UUID.randomUUID(),plan,name);
        member=account("CLIENTE",true);
        when(provider.configured()).thenReturn(true);
        when(provider.createLink(any(),any(),any(),any())).thenReturn(json.readTree("{\"id\":\"link_ci_12345678\",\"url\":\"https://pago.culqi.com/ci-test\"}"));
    }

    @Test void publicPlansAreAttributedAndPendingPurchaseIsRecoverableWithoutActivation() {
        assertTrue(directory.plans(branch).stream().anyMatch(p->p.id().equals(plan)&&p.conditions()!=null));
        UUID legacy=UUID.randomUUID();
        jdbc.update("INSERT INTO plans(id,name,duration_days,price_pen) VALUES (?, ?,30,1)",legacy,"Sin empresa "+legacy);
        assertTrue(directory.plans(branch).stream().noneMatch(p->p.id().equals(legacy)));
        assertThrows(ConflictException.class,()->directory.create(member,new DirectoryMembershipService.Create(UUID.randomUUID(),branch,plan,UUID.randomUUID(),true)));
        UUID request=UUID.randomUUID();
        var intent=directory.create(member,new DirectoryMembershipService.Create(request,branch,plan,version(),true));
        assertFalse(intent.membershipActivated());
        assertEquals(intent.id(),directory.create(member,new DirectoryMembershipService.Create(request,branch,plan,version(),true)).id());
        assertEquals(intent.id(),directory.create(member,new DirectoryMembershipService.Create(UUID.randomUUID(),branch,plan,version(),true)).id());
        assertEquals(intent.id(),directory.current(member).id());
        assertTrue(jdbc.queryForObject("SELECT directory_only FROM accounts WHERE email=?",Boolean.class,member));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM memberships m JOIN clients c ON c.id=m.client_id JOIN accounts a ON a.id=c.account_id WHERE a.email=?",Integer.class,member));
        assertThrows(ResourceNotFoundException.class,()->directory.status(account("CLIENTE",true),intent.id()));
        verify(provider,times(1)).createLink(any(),any(),any(),any());
    }

    @Test void verifiedWebhookActivatesOnceAndRefundReducesEvidencedCommissionCollection() throws Exception {
        String operator=account("SUPER_ADMIN",false);
        UUID actor=jdbc.queryForObject("SELECT id FROM accounts WHERE email=?",UUID.class,operator);
        jdbc.update("INSERT INTO commercial_changes(id,organization_id,version,status,motive,terms_text,percentage_rate,max_branches,max_users,effective_at,proposed_by,accepted_at,accepted_by) SELECT ?,?,COALESCE(MAX(version),0)+1,'APPLIED','Prueba de contrato','Condiciones de prueba',0.03,100,1000,NOW()-INTERVAL '2 days',?,NOW()-INTERVAL '1 day',? FROM commercial_changes WHERE organization_id=?",UUID.randomUUID(),org,actor,actor,org);
        var intent=directory.create(member,new DirectoryMembershipService.Create(UUID.randomUUID(),branch,plan,version(),true));
        String event="evt_ci_12345678",charge="chr_ci_12345678";
        when(provider.event(event)).thenReturn(json.readTree("{\"id\":\""+event+"\",\"type\":\"charge.creation.succeeded\",\"data\":{\"id\":\""+charge+"\"}}"));
        var verified=json.readTree("{\"id\":\""+charge+"\",\"response_code\":\"venta_exitosa\",\"link_id\":\"link_ci_12345678\",\"currency_code\":\"PEN\",\"amount\":10000,\"net_amount\":9557,\"fee_details\":[{\"currency_code\":\"PEN\",\"total_amount\":443}],\"amount_refunded\":0}");
        when(provider.charge(charge)).thenReturn(verified);
        links.processEvent(event);
        links.processEvent(event);
        assertTrue(directory.status(member,intent.id()).membershipActivated());
        assertFalse(jdbc.queryForObject("SELECT directory_only FROM accounts WHERE email=?",Boolean.class,member));
        UUID payment=jdbc.queryForObject("SELECT sale_payment_id FROM membership_payment_links WHERE id=(SELECT payment_link_id FROM directory_membership_intents WHERE id=?)",UUID.class,intent.id());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM membership_financials WHERE payment_id=?",Integer.class,payment));
        assertEquals(0,new BigDecimal("4.43").compareTo(jdbc.queryForObject("SELECT gateway_fee_pen FROM membership_financials WHERE payment_id=?",BigDecimal.class,payment)));
        ((com.fasterxml.jackson.databind.node.ObjectNode)verified).put("amount_refunded",2500);
        UUID refund=UUID.randomUUID();
        financials.refundCash(operator,payment,refund,new BigDecimal("25.00"),"Devolución acordada","constancia-ci-123");
        financials.refundCash(operator,payment,refund,new BigDecimal("25.00"),"Devolución acordada","constancia-ci-123");
        UUID ledger=jdbc.queryForObject("SELECT id FROM commission_ledger WHERE operation_type='MEMBERSHIP' AND source_operation_id=?",UUID.class,payment);
        var evidence=new CommissionCollectionService.Evidence(UUID.randomUUID(),new BigDecimal("2.25"),"transferencia-ci-123",Instant.now().minusSeconds(10),"Cobro confirmado de prueba");
        assertThrows(ConflictException.class,()->collections.record(operator,ledger,new CommissionCollectionService.Evidence(UUID.randomUUID(),new BigDecimal("3.00"),"importe-incorrecto-ci",Instant.now().minusSeconds(10),null)));
        collections.record(operator,ledger,evidence);
        collections.record(operator,ledger,evidence);
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM commission_collection_evidence WHERE ledger_id=?",Integer.class,ledger));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM membership_financial_refunds WHERE payment_id=?",Integer.class,payment));
        assertEquals("COBRADA",jdbc.queryForObject("SELECT ledger_status FROM commission_ledger WHERE id=?",String.class,ledger));
        assertThrows(AccessDeniedException.class,()->collections.record(member,ledger,evidence));
    }

    @Test void unconfiguredPaymentAndUnacceptedTermsCannotCreateAnIntent() {
        when(provider.configured()).thenReturn(false);
        assertThrows(ConflictException.class,()->directory.create(member,new DirectoryMembershipService.Create(UUID.randomUUID(),branch,plan,version(),true)));
        assertThrows(IllegalArgumentException.class,()->directory.create(member,new DirectoryMembershipService.Create(UUID.randomUUID(),branch,plan,version(),false)));
        assertNull(directory.current(member));
        assertThrows(ConflictException.class,()->platform.recordSettledCommission(org,"SUPPLEMENT",UUID.randomUUID(),"inventada","PAID",BigDecimal.TEN,null,null));
    }

    @Test void lateChargeOnCancelledIntentIsRecordedForReviewWithoutActivation() throws Exception {
        var intent=directory.create(member,new DirectoryMembershipService.Create(UUID.randomUUID(),branch,plan,version(),true));
        UUID link=jdbc.queryForObject("SELECT payment_link_id FROM directory_membership_intents WHERE id=?",UUID.class,intent.id());
        jdbc.update("UPDATE membership_payment_links SET status='CANCELLED' WHERE id=?",link);
        String event="evt_ci_late_12345678",charge="chr_ci_late_12345678";
        when(provider.event(event)).thenReturn(json.readTree("{\"id\":\""+event+"\",\"type\":\"charge.creation.succeeded\",\"data\":{\"id\":\""+charge+"\"}}"));
        when(provider.charge(charge)).thenReturn(json.readTree("{\"id\":\""+charge+"\",\"response_code\":\"venta_exitosa\",\"link_id\":\"link_ci_12345678\",\"currency_code\":\"PEN\",\"amount\":10000}"));
        links.processEvent(event);
        assertEquals("REVIEW",directory.status(member,intent.id()).status());
        assertFalse(directory.status(member,intent.id()).membershipActivated());
        assertEquals(charge,jdbc.queryForObject("SELECT provider_transaction_id FROM membership_payment_links WHERE id=?",String.class,link));
    }

    @Test void cashRefundConstancyIsIdempotentEvenWhenBrowserGeneratesANewRequestId() {
        String operator=account("ADMIN_EMPRESA",false);
        UUID author=jdbc.queryForObject("SELECT id FROM accounts WHERE email=?",UUID.class,operator);
        jdbc.update("""
            INSERT INTO commercial_changes(id,organization_id,version,status,motive,terms_text,percentage_rate,
                max_branches,max_users,effective_at,proposed_by,accepted_at,accepted_by)
            SELECT ?,?,COALESCE(MAX(version),0)+1,'APPLIED','Contrato de prueba','Condiciones de prueba',0.03,
                100,1000,NOW()-INTERVAL '2 days',?,NOW()-INTERVAL '1 day',? FROM commercial_changes WHERE organization_id=?
            """,UUID.randomUUID(),org,author,author,org);
        String cashMember=account("CLIENTE",false);
        UUID account=jdbc.queryForObject("SELECT id FROM accounts WHERE email=?",UUID.class,cashMember),client=UUID.randomUUID();
        jdbc.update("INSERT INTO clients(id,first_name,last_name,birth_date,email,account_id,branch_id) VALUES (?,'Socio','Efectivo','1990-01-01',?,?,?)",client,cashMember,account,branch);
        var operation=com.gymvip.features.memberships.dto.MembershipQuoteRequest.Operation.ENROLL;
        var quote=memberships.quote(new com.gymvip.features.memberships.dto.MembershipQuoteRequest(client,plan,operation));
        var sale=memberships.sell(new com.gymvip.features.memberships.dto.MembershipSaleRequest(client,plan,operation,
                quote.fingerprint(),quote.pricePen(),"EFECTIVO","Recibo de prueba"),"cash_"+UUID.randomUUID(),operator);
        String reason="Devolución verificada en caja",reference="EFECTIVO-DEV-0001";
        var first=financials.refundCash(operator,sale.paymentId(),UUID.randomUUID(),new BigDecimal("10.00"),reason,reference);
        var repeated=financials.refundCash(operator,sale.paymentId(),UUID.randomUUID(),new BigDecimal("10.00"),reason,reference);
        assertEquals(first.get("id"),repeated.get("id"));
        assertEquals(new BigDecimal("10.00"),jdbc.queryForObject("SELECT refunded_amount_pen FROM membership_financials WHERE payment_id=?",BigDecimal.class,sale.paymentId()));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM membership_financial_refunds WHERE payment_id=?",Integer.class,sale.paymentId()));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM commission_ledger WHERE operation_type='MEMBERSHIP_REFUND' AND source_reference=?",Integer.class,sale.paymentId().toString()));
        assertThrows(ConflictException.class,()->financials.refundCash(operator,sale.paymentId(),UUID.randomUUID(),new BigDecimal("11.00"),reason,reference));
    }

    @Test void historicalCommissionWithoutPaymentProofDoesNotInflateMetricsOrBecomeCollectible() {
        BigDecimal before=(BigDecimal)platform.getGlobalPlatformMetrics().get("platformCommissionsPen");
        UUID legacy=UUID.randomUUID();
        jdbc.update("""
            INSERT INTO commission_ledger(id,organization_id,operation_type,source_operation_id,source_reference,
                payment_status,gross_amount_pen,gateway_fee_pen,platform_commission_pen,gym_net_amount_pen,
                ledger_status,settled_period,notes)
            VALUES (?,?,'SUPPLEMENT',?,'Legado no acreditado','PAID',10000,0,9999,1,'COBRADA','2026-11','Revisión histórica')
            """,legacy,org,UUID.randomUUID());
        assertEquals(0,before.compareTo((BigDecimal)platform.getGlobalPlatformMetrics().get("platformCommissionsPen")));
        var row=platform.listCommissionLedger(org,null).stream().filter(item -> legacy.equals(item.get("id"))).findFirst().orElseThrow();
        assertEquals("HISTORICAL_PENDING_VERIFICATION",row.get("verificationStatus"));
        assertNull(row.get("collectibleAmountPen"));
        String operator=account("SUPER_ADMIN",false);
        assertThrows(ConflictException.class,()->collections.record(operator,legacy,new CommissionCollectionService.Evidence(
                UUID.randomUUID(),new BigDecimal("9999.00"),"LEGACY-RECEIPT-01",Instant.now().minusSeconds(1),"Evidencia de prueba")));
    }


    @Test void expiredAttemptIsHistoricalAndCanBeReplacedWithoutDuplicatingIdentity() throws Exception {
        uniqueProviderLinks();
        UUID request=UUID.randomUUID();
        var original=directory.create(member,new DirectoryMembershipService.Create(request,branch,plan,version(),true));
        UUID originalClient=jdbc.queryForObject("SELECT client_id FROM directory_membership_intents WHERE id=?",UUID.class,original.id());
        expire(original.id());
        assertEquals("EXPIRED",directory.current(member).status());
        assertEquals(original.id(),directory.create(member,new DirectoryMembershipService.Create(request,branch,plan,version(),true)).id());
        var replacement=directory.create(member,new DirectoryMembershipService.Create(UUID.randomUUID(),branch,plan,version(),true));
        assertNotEquals(original.id(),replacement.id());
        assertEquals(replacement.id(),directory.current(member).id());
        assertEquals(originalClient,jdbc.queryForObject("SELECT client_id FROM directory_membership_intents WHERE id=?",UUID.class,replacement.id()));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM clients c JOIN accounts a ON a.id=c.account_id WHERE a.email=?",Integer.class,member));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM documents WHERE client_id=?",Integer.class,originalClient));
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM directory_membership_intents WHERE client_id=?",Integer.class,originalClient));
        assertEquals("EXPIRED",jdbc.queryForObject("SELECT closure_reason FROM directory_membership_intents WHERE id=?",String.class,original.id()));
    }

    @Test void repeatedLateChargeCannotActivateAClosedAttemptOrReplaceTheNewPurchase() throws Exception {
        uniqueProviderLinks();
        var original=directory.create(member,new DirectoryMembershipService.Create(UUID.randomUUID(),branch,plan,version(),true));
        expire(original.id());
        var replacement=directory.create(member,new DirectoryMembershipService.Create(UUID.randomUUID(),branch,plan,version(),true));
        verifiedEvent("evt_ci_late_closed_123", "chr_ci_late_closed_123",original.id(),false);
        links.processEvent("evt_ci_late_closed_123");
        links.processEvent("evt_ci_late_closed_123");
        assertEquals("REVIEW",directory.status(member,original.id()).status());
        assertFalse(directory.status(member,original.id()).membershipActivated());
        assertEquals(replacement.id(),directory.current(member).id());
        assertEquals("PENDING",directory.current(member).status());
        assertTrue(jdbc.queryForObject("SELECT directory_only FROM accounts WHERE email=?",Boolean.class,member));
        verifiedEvent("evt_ci_new_purchase_123", "chr_ci_new_purchase_123",replacement.id(),false);
        links.processEvent("evt_ci_new_purchase_123");
        links.processEvent("evt_ci_new_purchase_123");
        assertTrue(directory.status(member,replacement.id()).membershipActivated());
        assertTrue(directory.current(member).membershipActivated());
        assertEquals("REVIEW",directory.status(member,original.id()).status());
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM payment_records p JOIN memberships m ON m.id=p.membership_id JOIN clients c ON c.id=m.client_id JOIN accounts a ON a.id=c.account_id WHERE a.email=?",Integer.class,member));
    }

    @Test void reviewRemainsReviewOnRepeatedWebhookAndDoesNotCreateAMembership() throws Exception {
        var intent=directory.create(member,new DirectoryMembershipService.Create(UUID.randomUUID(),branch,plan,version(),true));
        jdbc.update("UPDATE membership_payment_links SET status='CANCELLED' WHERE id=(SELECT payment_link_id FROM directory_membership_intents WHERE id=?)",intent.id());
        verifiedEvent("evt_ci_cancelled_repeat_123","chr_ci_cancelled_repeat_123",intent.id(),false);
        links.processEvent("evt_ci_cancelled_repeat_123");
        links.processEvent("evt_ci_cancelled_repeat_123");
        assertEquals("REVIEW",directory.current(member).status());
        assertFalse(directory.current(member).membershipActivated());
        var recovered=directory.create(member,new DirectoryMembershipService.Create(UUID.randomUUID(),branch,plan,version(),true));
        assertEquals(intent.id(),recovered.id());
        assertEquals("REVIEW",recovered.status());
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM directory_membership_intents WHERE account_id=(SELECT id FROM accounts WHERE email=?)",Integer.class,member));
        verify(provider,times(1)).createLink(any(),any(),any(),any());
        assertTrue(jdbc.queryForObject("SELECT directory_only FROM accounts WHERE email=?",Boolean.class,member));
    }

    @Test void feeReconciliationAfterRefundPreservesSnapshotAndReversal() throws Exception {
        String operator=account("SUPER_ADMIN",false);
        UUID author=jdbc.queryForObject("SELECT id FROM accounts WHERE email=?",UUID.class,operator);
        jdbc.update("""
            INSERT INTO commercial_changes(id,organization_id,version,status,motive,terms_text,percentage_rate,
                max_branches,max_users,effective_at,proposed_by,accepted_at,accepted_by)
            SELECT ?,?,COALESCE(MAX(version),0)+1,'APPLIED','Contrato de prueba','Condiciones de prueba',0.03,
                100,1000,NOW()-INTERVAL '2 days',?,NOW()-INTERVAL '1 day',? FROM commercial_changes WHERE organization_id=?
            """,UUID.randomUUID(),org,author,author,org);
        var intent=directory.create(member,new DirectoryMembershipService.Create(UUID.randomUUID(),branch,plan,version(),true));
        var charge=verifiedEvent("evt_ci_fee_later_123","chr_ci_fee_later_123",intent.id(),false);
        links.processEvent("evt_ci_fee_later_123");
        UUID payment=jdbc.queryForObject("SELECT sale_payment_id FROM membership_payment_links WHERE id=(SELECT payment_link_id FROM directory_membership_intents WHERE id=?)",UUID.class,intent.id());
        assertNull(jdbc.queryForObject("SELECT gateway_fee_pen FROM membership_financials WHERE payment_id=?",BigDecimal.class,payment));
        ((com.fasterxml.jackson.databind.node.ObjectNode)charge).put("amount_refunded",2500);
        financials.refundCash(operator,payment,UUID.randomUUID(),new BigDecimal("25.00"),"Devolución confirmada","REFUND-BEFORE-FEE-001");
        financials.reconcileFee(operator,payment,new BigDecimal("4.43"),"FEE-CONFIRMED-001");
        financials.reconcileFee(operator,payment,new BigDecimal("4.43"),"FEE-CONFIRMED-001");
        assertEquals(new BigDecimal("92.57"),jdbc.queryForObject("SELECT gym_net_amount_pen FROM membership_financials WHERE payment_id=?",BigDecimal.class,payment));
        assertEquals(new BigDecimal("25.00"),jdbc.queryForObject("SELECT refunded_amount_pen FROM membership_financials WHERE payment_id=?",BigDecimal.class,payment));
        assertEquals(new BigDecimal("0.75"),jdbc.queryForObject("SELECT SUM(commission_reversal_pen) FROM membership_financial_refunds WHERE payment_id=?",BigDecimal.class,payment));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM commission_ledger WHERE operation_type='MEMBERSHIP' AND source_operation_id=?",Integer.class,payment));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM commission_ledger WHERE operation_type='MEMBERSHIP_REFUND' AND source_reference=?",Integer.class,payment.toString()));
        var breakdown=financials.list(operator,org,branch).stream().filter(row->payment.equals(row.get("paymentId"))).findFirst().orElseThrow();
        assertEquals(new BigDecimal("68.32"),breakdown.get("netAfterRefundPen"));
        assertThrows(ConflictException.class,()->financials.reconcileFee(operator,payment,new BigDecimal("5.00"),"DIFFERENT-FEE-001"));
    }

    private void uniqueProviderLinks() {
        when(provider.createLink(any(),any(),any(),any())).thenAnswer(call->json.createObjectNode()
            .put("id","link_ci_"+call.getArgument(0)).put("url","https://pago.culqi.com/ci-test"));
    }
    private void expire(UUID intent) {
        jdbc.update("UPDATE membership_payment_links SET expires_at_utc=CURRENT_TIMESTAMP-INTERVAL '1 day' WHERE id=(SELECT payment_link_id FROM directory_membership_intents WHERE id=?)",intent);
    }
    private com.fasterxml.jackson.databind.JsonNode verifiedEvent(String event,String charge,UUID intent,boolean withFee) {
        String providerLink=jdbc.queryForObject("SELECT provider_link_id FROM membership_payment_links WHERE id=(SELECT payment_link_id FROM directory_membership_intents WHERE id=?)",String.class,intent);
        var verified=json.createObjectNode().put("id",charge).put("response_code","venta_exitosa")
            .put("link_id",providerLink).put("currency_code","PEN").put("amount",10000).put("amount_refunded",0);
        if(withFee) {
            verified.put("net_amount",9557);
            verified.putArray("fee_details").addObject().put("currency_code","PEN").put("total_amount",443);
        }
        when(provider.event(event)).thenReturn(json.createObjectNode().put("id",event).put("type","charge.creation.succeeded")
            .set("data",json.createObjectNode().put("id",charge)));
        when(provider.charge(charge)).thenReturn(verified);
        return verified;
    }

    private UUID version() { return jdbc.queryForObject("SELECT id FROM plan_versions WHERE plan_id=?",UUID.class,plan); }

    private String account(String role,boolean directoryOnly) {
        UUID id=UUID.randomUUID(); String email=id+"@example.test";
        jdbc.update("INSERT INTO accounts(id,email,password_hash,organization_id,directory_only,first_name,last_name,phone) VALUES (?,?,'not-used',?,?,'Socio','Prueba','+51999999999')",id,email,org,directoryOnly);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES (?,?)",id,role);
        if(directoryOnly) jdbc.update("INSERT INTO member_identities(account_id,declared_dni,birth_date,email_verified_at,whatsapp_verified_at,terms_version,consented_at) VALUES (?,?,'1990-01-01',NOW(),NOW(),'v2.1-2026-11-29',NOW())",id,String.format("%08d",Math.floorMod(id.hashCode(),100000000)));
        return email;
    }
}
