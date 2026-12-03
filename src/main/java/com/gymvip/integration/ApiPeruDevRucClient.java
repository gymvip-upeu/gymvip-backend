package com.gymvip.integration;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Locale;

@Component
public class ApiPeruDevRucClient {
    private final RestClient client;
    private final String token;
    private final boolean enabled;
    private final Clock clock;

    @Autowired
    public ApiPeruDevRucClient(RestClient.Builder builder, Clock clock,
            @Value("${app.apiperudev.base-url:https://api.apiperu.dev}") String baseUrl,
            @Value("${app.apiperudev.token:${APIPERUDEV_TOKEN:}}") String token,
            @Value("${app.apiperudev.enabled:true}") boolean enabled,
            @Value("${app.apiperudev.timeout-ms:5000}") int timeoutMs) {
        var factory = new SimpleClientHttpRequestFactory();
        int boundedTimeout=Math.max(250,Math.min(timeoutMs,30_000));
        factory.setConnectTimeout(Duration.ofMillis(boundedTimeout));
        factory.setReadTimeout(Duration.ofMillis(boundedTimeout));
        this.client = builder.requestFactory(factory).baseUrl(baseUrl.replaceAll("/+$", "")).build();
        this.token = token == null ? "" : token.trim();
        this.enabled = enabled;
        this.clock = clock;
    }

    ApiPeruDevRucClient(RestClient client, Clock clock, String token, boolean enabled) {
        this.client = client;
        this.clock = clock;
        this.token = token == null ? "" : token.trim();
        this.enabled = enabled;
    }

    public record Lookup(boolean success, String code, boolean retryable, String message, String ruc,
                         String businessName, String fiscalStatus, String fiscalCondition,
                         String address, Instant checkedAt,boolean cached,long cacheAgeSeconds,String source) {
        public Lookup(boolean success,String code,boolean retryable,String message,String ruc,String businessName,
                String fiscalStatus,String fiscalCondition,String address,Instant checkedAt){
            this(success,code,retryable,message,ruc,businessName,fiscalStatus,fiscalCondition,address,checkedAt,false,0,"APIPERUDEV");
        }
        public Lookup asCached(Instant now){
            return new Lookup(success,code,retryable,message,ruc,businessName,fiscalStatus,fiscalCondition,address,checkedAt,
                    true,Math.max(0,Duration.between(checkedAt,now).getSeconds()),source);
        }
        @Override public String toString(){return "Lookup[code="+code+", success="+success+", cached="+cached+", checkedAt="+checkedAt+"]";}
    }

    public static boolean validRuc(String ruc) {
        if (ruc == null || !ruc.matches("[0-9]{11}")) return false;
        int[] weights = {5, 4, 3, 2, 7, 6, 5, 4, 3, 2};
        int sum = 0;
        for (int index = 0; index < weights.length; index++) {
            sum += (ruc.charAt(index) - '0') * weights[index];
        }
        int check = 11 - sum % 11;
        if (check == 10) check = 0;
        if (check == 11) check = 1;
        return check == ruc.charAt(10) - '0';
    }

    public Lookup lookup(String ruc) {
        if (!validRuc(ruc)) return failure(ruc, "INVALID_RUC", false, "Revisa los once dígitos y el dígito verificador del RUC.");
        if (!enabled || token.isBlank()) {
            return failure(ruc, "PROVIDER_NOT_CONFIGURED", false, "La consulta fiscal requiere configurar el proveedor en el servidor.");
        }
        try {
            JsonNode response = client.post().uri("/ruc")
                    .header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON)
                    .body(Map.of("ruc", ruc)).retrieve().body(JsonNode.class);
            if(response!=null && response.path("success").isBoolean() && !response.path("success").asBoolean()){
                return switch(response.path("code").asText("")){
                    case "invalid_input"->failure(ruc,"INVALID_RUC",false,"El proveedor rechazó el formato del RUC.");
                    case "document_not_found"->failure(ruc,"DOCUMENT_NOT_FOUND",false,"El proveedor no encontró el RUC consultado.");
                    case "quota_exceeded"->failure(ruc,"PROVIDER_QUOTA_EXCEEDED",false,"La cuota del proveedor requiere revisión antes de consultar nuevamente.");
                    case "upstream_unavailable"->failure(ruc,"PROVIDER_UNAVAILABLE",true,"El proveedor fiscal no está disponible. Puedes reintentar más tarde.");
                    default->failure(ruc,"PROVIDER_INVALID_RESPONSE",false,"No se obtuvo una respuesta fiscal válida.");
                };
            }
            if (response == null || !response.path("success").isBoolean() || !response.path("success").asBoolean()
                    ||response.has("code")&&!"found".equals(response.path("code").asText())) {
                return failure(ruc, "PROVIDER_INVALID_RESPONSE", false, "No se obtuvo una respuesta fiscal válida.");
            }
            JsonNode data = response.path("data");
            String name = data.path("nombre_o_razon_social").asText("").trim();
            String status = data.path("estado").asText("").trim().toUpperCase(Locale.ROOT);
            String condition = data.path("condicion").asText("").trim().toUpperCase(Locale.ROOT);
            if (!ruc.equals(data.path("ruc").asText()) || name.isBlank() || name.length()>200
                    ||status.isBlank()||status.length()>24||condition.isBlank()||condition.length()>24) {
                return failure(ruc, "PROVIDER_INVALID_RESPONSE", false, "La respuesta fiscal no corresponde a la solicitud.");
            }
            return new Lookup(true, "FOUND", false, "Consulta fiscal registrada. Revisa representación y contacto antes de aprobar.",
                    ruc, name, status, condition, data.path("direccion").asText(null), clock.instant());
        } catch (RestClientResponseException error) {
            return switch (error.getStatusCode().value()) {
                case 400 -> failure(ruc, "INVALID_RUC", false, "El proveedor rechazó el RUC. Revisa sus datos.");
                case 404 -> failure(ruc, "DOCUMENT_NOT_FOUND", false, "El proveedor no encontró el RUC consultado.");
                case 401, 403 -> failure(ruc, "PROVIDER_AUTH_ERROR", false, "La credencial del proveedor fiscal requiere revisión.");
                case 429 -> failure(ruc, "PROVIDER_QUOTA_EXCEEDED", false, "La cuota o frecuencia del proveedor requiere revisión antes de consultar nuevamente.");
                default -> failure(ruc, "PROVIDER_UNAVAILABLE", true, "El proveedor fiscal no está disponible. Puedes reintentar.");
            };
        } catch (RestClientException error) {
            if(error instanceof org.springframework.web.client.UnknownContentTypeException || malformed(error))
                return failure(ruc,"PROVIDER_INVALID_RESPONSE",false,"La respuesta fiscal no pudo procesarse.");
            return failure(ruc, "PROVIDER_UNAVAILABLE", true, "No se pudo consultar al proveedor fiscal. Puedes reintentar.");
        } catch(org.springframework.http.converter.HttpMessageConversionException error){
            return failure(ruc,"PROVIDER_INVALID_RESPONSE",false,"La respuesta fiscal no pudo procesarse.");
        }
    }

    private static boolean malformed(Throwable error){
        for(Throwable cause=error;cause!=null;cause=cause.getCause())
            if(cause instanceof org.springframework.http.converter.HttpMessageConversionException)return true;
        return false;
    }

    private Lookup failure(String ruc, String code, boolean retryable, String message) {
        return new Lookup(false, code, retryable, message, ruc, null, null, null, null, clock.instant());
    }

    public static HttpStatus status(Lookup result) {
        return switch (result.code()) {
            case "FOUND" -> HttpStatus.OK;
            case "INVALID_RUC" -> HttpStatus.BAD_REQUEST;
            case "DOCUMENT_NOT_FOUND" -> HttpStatus.NOT_FOUND;
            case "RATE_LIMITED", "PROVIDER_QUOTA_EXCEEDED" -> HttpStatus.TOO_MANY_REQUESTS;
            case "PROVIDER_INVALID_RESPONSE" -> HttpStatus.BAD_GATEWAY;
            default -> HttpStatus.SERVICE_UNAVAILABLE;
        };
    }
}
