package com.gymvip.integration;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
class MercadoPagoSandboxClientTest {
 private static final UUID ORG=UUID.fromString("11111111-1111-4111-8111-111111111111");
 private static final String ORDER="ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9",TOKEN="APP_USR-fixture-only-not-real-12345";
 private final ObjectMapper json=new ObjectMapper();
 private final RestClient.Builder builder=RestClient.builder().baseUrl("https://api.mercadopago.com");
 private final MockRestServiceServer server=MockRestServiceServer.bindTo(builder).build();
 private MercadoPagoSandboxClient client()throws Exception {
  String data=Base64.getEncoder().encodeToString(json.writeValueAsBytes(Map.of(ORG.toString(),Map.of("accessToken",TOKEN,"collectorId","1234567","webhookSecret","fixture-webhook-secret"))));
  return new MercadoPagoSandboxClient(builder.build(),json,true,data,"https://gymvip-frontend.vercel.app/","https://gymvip-api-pilot.salmonwave-b60d55e2.westus.azurecontainerapps.io");
 }
 private void merchant(String tag,String id) {
  server.expect(requestTo("https://api.mercadolibre.com/users/me")).andExpect(header("Authorization","Bearer "+TOKEN)).andRespond(withSuccess("{\"id\":\""+id+"\",\"site_id\":\"MPE\",\"tags\":[\""+tag+"\"]}",MediaType.APPLICATION_JSON));
 }
 private ObjectNode order(UUID operation,String status) {
  ObjectNode n=json.createObjectNode();n.put("id",ORDER).put("type","online").put("processing_mode","manual").put("user_id","1234567").put("country_code","PER").put("currency","PEN").put("external_reference",operation.toString()).put("status",status).put("status_detail","processed".equals(status)?"accredited":"created").put("total_amount","120.50").put("total_paid_amount","processed".equals(status)?"120.50":"0.00").put("checkout_url","https://www.mercadopago.com.pe/checkout/v1/redirect?order_id="+ORDER);
  if("processed".equals(status))n.putObject("transactions").putArray("payments").addObject().put("id","PAY01KS5AJ6HTK2HRQ3XJ3C2JCKP9").put("status","processed").put("status_detail","accredited").put("paid_amount","120.50");
  return n;
 }
 @Test void configurationAndLegacyVerificationCannotAuthorizeAnotherOrganization()throws Exception {
  var c=client();assertTrue(c.configured(ORG));assertFalse(c.configured(UUID.randomUUID()));assertFalse(c.verifyPayment("123",BigDecimal.ONE).isSuccessful());
  assertThrows(IllegalStateException.class,()->c.createCheckout(UUID.randomUUID(),UUID.randomUUID(),BigDecimal.TEN,Instant.now().plusSeconds(900)));server.verify();
 }
 @Test void createsOrdersApiWithStringServerAmountAndUuidIdempotencyAfterTestSellerProof()throws Exception {
  var c=client();UUID operation=UUID.randomUUID();merchant("test_user","1234567");
  server.expect(requestTo("https://api.mercadopago.com/v1/orders")).andExpect(method(HttpMethod.POST)).andExpect(header("X-Idempotency-Key",operation.toString())).andExpect(jsonPath("$.type").value("online")).andExpect(jsonPath("$.processing_mode").value("manual")).andExpect(jsonPath("$.total_amount").value("120.50")).andExpect(jsonPath("$.items[0].unit_price").value("120.50")).andExpect(jsonPath("$.external_reference").value(operation.toString())).andRespond(withSuccess(order(operation,"created").toString(),MediaType.APPLICATION_JSON));
  assertEquals(ORDER,c.createCheckout(ORG,operation,new BigDecimal("120.50"),Instant.now().plusSeconds(900)).id());server.verify();
 }
 @Test void realMerchantCannotCreateOrdersEvenWithEnabledFlagAndAppUsrToken()throws Exception {
  var c=client();merchant("normal","1234567");assertThrows(IllegalStateException.class,()->c.createCheckout(ORG,UUID.randomUUID(),BigDecimal.TEN,Instant.now().plusSeconds(900)));server.verify();
 }
 @Test void authoritativeTestOrderCannotInventMissingGatewayFees()throws Exception {
  var c=client();UUID operation=UUID.randomUUID();merchant("test_user","1234567");server.expect(requestTo("https://api.mercadopago.com/v1/orders/"+ORDER)).andRespond(withSuccess(order(operation,"processed").toString(),MediaType.APPLICATION_JSON));
  var proof=c.lookupCheckoutPayment(ORG,ORDER);assertEquals("approved",proof.status());assertEquals(operation,proof.operationId());assertEquals(new BigDecimal("120.50"),proof.amountPen());assertNull(proof.gatewayFeePen());assertNull(proof.merchantNetPen());server.verify();
 }
 @Test void unpaidOrdersMayOmitPaidTotalWithoutBecomingApproved()throws Exception {
  var c=client();UUID operation=UUID.randomUUID();
  for(String status:List.of("created","canceled","expired")) {
   ObjectNode body=order(operation,status);body.remove(List.of("total_paid_amount","status_detail","transactions"));
   merchant("test_user","1234567");server.expect(requestTo("https://api.mercadopago.com/v1/orders/"+ORDER)).andRespond(withSuccess(body.toString(),MediaType.APPLICATION_JSON));
  }
  for(String status:List.of("created","canceled","expired")) {
   var proof=assertDoesNotThrow(()->c.lookupCheckoutPayment(ORG,ORDER));assertEquals(status,proof.status());assertNotEquals("approved",proof.status());
   assertEquals(operation,proof.operationId());assertEquals(new BigDecimal("120.50"),proof.amountPen());assertEquals(new BigDecimal("0.00"),proof.refundedAmountPen());
  }
  server.verify();
 }
 @Test void missingPaidTotalNeverConfirmsProcessedUnknownOrPaymentActivity()throws Exception {
  var c=client();List<ObjectNode> invalid=new ArrayList<>();
  ObjectNode paid=order(UUID.randomUUID(),"processed");paid.remove("total_paid_amount");invalid.add(paid);
  ObjectNode unknown=order(UUID.randomUUID(),"processing");unknown.remove("total_paid_amount");invalid.add(unknown);
  ObjectNode activity=order(UUID.randomUUID(),"created");activity.remove("total_paid_amount");activity.putObject("transactions").putArray("payments").addObject().put("status","processed");invalid.add(activity);
  for(var body:invalid){merchant("test_user","1234567");server.expect(requestTo("https://api.mercadopago.com/v1/orders/"+ORDER)).andRespond(withSuccess(body.toString(),MediaType.APPLICATION_JSON));}
  for(var ignored:invalid)assertThrows(IllegalStateException.class,()->c.lookupCheckoutPayment(ORG,ORDER));server.verify();
 }
 @Test void absentPaidTotalWithNullOrEmptyTransactionsStillRemainsCreated()throws Exception {
  var c=client();UUID operation=UUID.randomUUID();
  ObjectNode empty=order(operation,"created");empty.remove("total_paid_amount");empty.putObject("transactions");
  ObjectNode nullable=order(operation,"created");nullable.remove("total_paid_amount");nullable.putNull("transactions");
  for(var body:List.of(empty,nullable)){merchant("test_user","1234567");server.expect(requestTo("https://api.mercadopago.com/v1/orders/"+ORDER)).andRespond(withSuccess(body.toString(),MediaType.APPLICATION_JSON));}
  for(int i=0;i<2;i++)assertEquals("created",c.lookupCheckoutPayment(ORG,ORDER).status());server.verify();
 }
 @Test void explicitlyNullPaidTotalIsNotEquivalentToAnOmittedTotal()throws Exception {
  var c=client();ObjectNode body=order(UUID.randomUUID(),"created");body.putNull("total_paid_amount");
  merchant("test_user","1234567");server.expect(requestTo("https://api.mercadopago.com/v1/orders/"+ORDER)).andRespond(withSuccess(body.toString(),MediaType.APPLICATION_JSON));
  assertThrows(IllegalStateException.class,()->c.lookupCheckoutPayment(ORG,ORDER));server.verify();
 }
 @Test void rawGatewayApprovedStatusCannotBypassOrdersAccreditation()throws Exception {
  var c=client();
  for(var body:List.of(order(UUID.randomUUID(),"approved"),order(UUID.randomUUID(),"processed").put("status","approved"))){
   merchant("test_user","1234567");server.expect(requestTo("https://api.mercadopago.com/v1/orders/"+ORDER)).andRespond(withSuccess(body.toString(),MediaType.APPLICATION_JSON));
  }
  assertThrows(IllegalStateException.class,()->c.lookupCheckoutPayment(ORG,ORDER));
  assertThrows(IllegalStateException.class,()->c.lookupCheckoutPayment(ORG,ORDER));server.verify();
 }
 @Test void productionOrderIdCannotReachProvider()throws Exception {
  var c=client();assertThrows(IllegalArgumentException.class,()->c.lookupCheckoutPayment(ORG,"ORD01KS5AJ6HTK2HRQ3XJ3C2JCKP9"));server.verify();
 }
 @Test void liveModeForeignSellerAndIncompletePaidAmountCannotAuthorizePickup()throws Exception {
  var c=client();List<ObjectNode> invalid=List.of(order(UUID.randomUUID(),"processed").put("live_mode",true),order(UUID.randomUUID(),"processed").put("user_id","999999"),order(UUID.randomUUID(),"processed").put("total_paid_amount","1.00"));
  for(var n:invalid){merchant("test_user","1234567");server.expect(requestTo("https://api.mercadopago.com/v1/orders/"+ORDER)).andRespond(withSuccess(n.toString(),MediaType.APPLICATION_JSON));}
  for(int i=0;i<invalid.size();i++)assertThrows(IllegalStateException.class,()->c.lookupCheckoutPayment(ORG,ORDER));server.verify();
 }
 @Test void cancelAndFullRefundUseOnlyTestOrdersAndStableIdempotencyHeaders()throws Exception {
  var c=client();UUID cancel=UUID.randomUUID(),refund=UUID.randomUUID();merchant("test_user","1234567");server.expect(requestTo("https://api.mercadopago.com/v1/orders/"+ORDER+"/cancel")).andExpect(method(HttpMethod.POST)).andExpect(header("X-Idempotency-Key",cancel.toString())).andRespond(withSuccess());
  merchant("test_user","1234567");server.expect(requestTo("https://api.mercadopago.com/v1/orders/"+ORDER+"/refund")).andExpect(method(HttpMethod.POST)).andExpect(header("X-Idempotency-Key",refund.toString())).andRespond(withSuccess());
  c.cancelCheckout(ORG,ORDER,cancel);c.refundCheckout(ORG,ORDER,refund);server.verify();
 }

 @Test void recoveryRejectsCheckoutUrlForAnotherOrderOrHost() throws Exception {
  var c=client();UUID operation=UUID.randomUUID();
  for(String url:List.of("https://attacker.example/checkout/v1/redirect?order_id="+ORDER,
      "https://www.mercadopago.com.pe/checkout/v1/redirect?order_id=ORDTST00000000000000000000")){
   merchant("test_user","1234567");
   server.expect(requestTo("https://api.mercadopago.com/v1/orders/"+ORDER))
       .andRespond(withSuccess(order(operation,"created").put("checkout_url",url).toString(),MediaType.APPLICATION_JSON));
  }
  assertThrows(IllegalStateException.class,()->c.lookupCheckoutPayment(ORG,ORDER));
  assertThrows(IllegalStateException.class,()->c.lookupCheckoutPayment(ORG,ORDER));server.verify();
 }
}
