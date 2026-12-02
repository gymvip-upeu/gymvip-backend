package com.gymvip.integration;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;

/** Prefix validation is only syntax. The client must prove a test_user seller before creating any checkout. */
public final class MercadoPagoSandboxPolicy {
    private MercadoPagoSandboxPolicy() {}
    public static void requireTestToken(String token) {
        if(token==null || !(token.startsWith("TEST-") || token.startsWith("APP_USR-")) || token.length()<16 || token.length()>512
                || token.chars().anyMatch(Character::isWhitespace))
            throw new IllegalArgumentException("La integración admite únicamente credenciales sandbox de Mercado Pago.");
    }
    public static URI requireCheckoutUrl(String value) {
        URI uri=secureUri(value);
        if(!"www.mercadopago.com.pe".equals(uri.getHost()) || !"/checkout/v1/redirect".equals(uri.getPath()))
            throw new IllegalArgumentException("El proveedor no devolvió el checkout Orders de Perú autorizado.");
        return uri;
    }
    public static boolean testOrderId(String id) { return id!=null && id.matches("ORDTST[A-Z0-9]{10,60}"); }
    public static URI secureUri(String value) {
        try {
            URI uri=URI.create(value);
            if(!"https".equals(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null
                    || uri.getFragment()!=null || (uri.getPort()!=-1 && uri.getPort()!=443) || value.length()>1000)
                throw new IllegalArgumentException();
            return uri;
        }catch(RuntimeException invalid){throw new IllegalArgumentException("Configura una URL HTTPS válida sin credenciales.");}
    }
    public static boolean validSignature(String paymentId,String requestId,String signature,String secret,Instant now) {
        try {
            if(!testOrderId(paymentId) || requestId==null
                    || !requestId.matches("[A-Za-z0-9_-]{1,120}") || signature==null || signature.length()>400
                    || secret==null || secret.length()<16 || now==null)return false;
            var fields=new HashMap<String,String>();
            for(String segment:signature.split(",",-1)) {
                String[] pair=segment.trim().split("=",2);
                if(pair.length!=2 || !java.util.Set.of("ts","v1").contains(pair[0])
                        || fields.putIfAbsent(pair[0],pair[1])!=null)return false;
            }
            String ts=fields.get("ts"),signatureHex=fields.get("v1");
            if(ts==null || !ts.matches("[0-9]{10}|[0-9]{13}") || signatureHex==null
                    || !signatureHex.matches("[0-9a-fA-F]{64}"))return false;
            long timestamp=Long.parseLong(ts),seconds=ts.length()==13?timestamp/1000:timestamp;
            if(Math.abs(now.getEpochSecond()-seconds)>300)return false;
            String manifest="id:"+paymentId+";request-id:"+requestId+";ts:"+ts+";";
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            return MessageDigest.isEqual(mac.doFinal(manifest.getBytes(StandardCharsets.UTF_8)),HexFormat.of().parseHex(signatureHex));
        }catch(Exception invalid){return false;}
    }
}
