package com.gymvip.features.organization.application;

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
        factory.setConnectTimeout(Duration.ofMillis(timeoutMs));
        factory.setReadTimeout(Duration.ofMillis(timeoutMs));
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
                         String address, Instant checkedAt) {}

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
            if (response == null || !response.path("success").asBoolean()) {
                return failure(ruc, "PROVIDER_INVALID_RESPONSE", true, "No se obtuvo una respuesta fiscal válida.");
            }
            JsonNode data = response.path("data");
            String name = data.path("nombre_o_razon_social").asText("").trim();
            String status = data.path("estado").asText("").trim();
            String condition = data.path("condicion").asText("").trim();
            if (!ruc.equals(data.path("ruc").asText()) || name.isBlank() || status.isBlank() || condition.isBlank()) {
                return failure(ruc, "PROVIDER_INVALID_RESPONSE", true, "La respuesta fiscal no corresponde a la solicitud.");
            }
            return new Lookup(true, "FOUND", false, "Consulta fiscal registrada. Revisa representación y contacto antes de aprobar.",
                    ruc, name, status, condition, data.path("direccion").asText(""), clock.instant());
        } catch (RestClientResponseException error) {
            return switch (error.getStatusCode().value()) {
                case 400 -> failure(ruc, "INVALID_RUC", false, "El proveedor rechazó el RUC. Revisa sus datos.");
                case 404 -> failure(ruc, "DOCUMENT_NOT_FOUND", false, "El proveedor no encontró el RUC consultado.");
                case 401, 403 -> failure(ruc, "PROVIDER_AUTH_ERROR", false, "La credencial del proveedor fiscal requiere revisión.");
                case 429 -> failure(ruc, "PROVIDER_QUOTA_EXCEEDED", true, "La cuota o frecuencia del proveedor requiere revisión.");
                default -> failure(ruc, "PROVIDER_UNAVAILABLE", true, "El proveedor fiscal no está disponible. Puedes reintentar.");
            };
        } catch (RestClientException error) {
            return failure(ruc, "PROVIDER_UNAVAILABLE", true, "No se pudo consultar al proveedor fiscal. Puedes reintentar.");
        }
    }

    private Lookup failure(String ruc, String code, boolean retryable, String message) {
        return new Lookup(false, code, retryable, message, ruc, null, null, null, null, clock.instant());
    }

    public static HttpStatus status(Lookup result) {
        return switch (result.code()) {
            case "FOUND" -> HttpStatus.OK;
            case "INVALID_RUC" -> HttpStatus.BAD_REQUEST;
            case "DOCUMENT_NOT_FOUND" -> HttpStatus.NOT_FOUND;
            case "PROVIDER_QUOTA_EXCEEDED" -> HttpStatus.TOO_MANY_REQUESTS;
            default -> HttpStatus.SERVICE_UNAVAILABLE;
        };
    }
}
