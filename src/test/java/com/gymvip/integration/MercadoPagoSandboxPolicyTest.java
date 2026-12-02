package com.gymvip.integration;
import org.junit.jupiter.api.Test;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import static org.junit.jupiter.api.Assertions.*;
class MercadoPagoSandboxPolicyTest {
 private static final String ORDER="ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9";
 private final String secret="fixture-webhook-secret-only";
 private final Instant now=Instant.parse("2026-12-02T12:00:00Z");
 private String signed(String id,String request,String ts)throws Exception {
  Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
  return "ts="+ts+",v1="+HexFormat.of().formatHex(mac.doFinal(("id:"+id+";request-id:"+request+";ts:"+ts+";").getBytes(StandardCharsets.UTF_8)));
 }
 @Test void ordersSignatureUsesExactIdAndRejectsExpiredOrDifferentRequests()throws Exception {
  String sig=signed(ORDER,"qa",Long.toString(now.getEpochSecond()));
  assertTrue(MercadoPagoSandboxPolicy.validSignature(ORDER,"qa",sig,secret,now));
  assertFalse(MercadoPagoSandboxPolicy.validSignature(ORDER.toLowerCase(),"qa",sig,secret,now));
  assertFalse(MercadoPagoSandboxPolicy.validSignature(ORDER,"other",sig,secret,now));
  assertFalse(MercadoPagoSandboxPolicy.validSignature(ORDER,"qa",sig,"different-secret",now));
  assertFalse(MercadoPagoSandboxPolicy.validSignature(ORDER,"qa",sig,secret,now.plusSeconds(301)));
  assertFalse(MercadoPagoSandboxPolicy.validSignature(ORDER,"qa",sig,secret,now.minusSeconds(301)));
 }
 @Test void productionOrdersAndMalformedDuplicateHeadersFailClosed()throws Exception {
  String sig=signed(ORDER,"qa",Long.toString(now.getEpochSecond()));
  for(String bad:new String[]{"",sig+",ts=1",sig+",v1=ff",sig.replace("v1=","v1=bad"),"ts=overflow,v1=ff"})assertFalse(MercadoPagoSandboxPolicy.validSignature(ORDER,"qa",bad,secret,now));
  assertFalse(MercadoPagoSandboxPolicy.validSignature("ORD01KS5AJ6HTK2HRQ3XJ3C2JCKP9","qa",sig,secret,now));
  assertFalse(MercadoPagoSandboxPolicy.validSignature(ORDER,null,sig,secret,now));
 }
 @Test void tokenPrefixDoesNotProveSandboxAndOrdersCheckoutHostIsExact() {
  assertDoesNotThrow(()->MercadoPagoSandboxPolicy.requireTestToken("APP_USR-fixture-not-real-12345"));
  for(String key:new String[]{"LIVE-not-real","","TEST-too-short","TEST-token with whitespace"})assertThrows(IllegalArgumentException.class,()->MercadoPagoSandboxPolicy.requireTestToken(key));
  assertDoesNotThrow(()->MercadoPagoSandboxPolicy.requireCheckoutUrl("https://www.mercadopago.com.pe/checkout/v1/redirect?order_id="+ORDER));
  for(String url:new String[]{"https://www.mercadopago.com.pe/live","http://www.mercadopago.com.pe/checkout/v1/redirect","https://www.mercadopago.com.pe.evil.test/checkout/v1/redirect","https://user:pass@www.mercadopago.com.pe/checkout/v1/redirect"})assertThrows(IllegalArgumentException.class,()->MercadoPagoSandboxPolicy.requireCheckoutUrl(url));
 }
}
