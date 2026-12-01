package com.gymvip.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.repository.IntegrationHealthRepository;
import org.springframework.core.env.Environment;
import java.net.URI;
import java.net.http.*;
import java.io.InputStream;
import java.time.Duration;
import java.util.*;

/** Explicit, bounded GET probes only. No delivery, quota-consuming lookup or charge. */
public final class IntegrationProbeGateway implements AutoCloseable {
    public record Outcome(boolean available,boolean authenticated,String errorCode,Map<String,Channel> channels) {}
    public record Channel(boolean enabled,String status,boolean configurationComplete,String effectiveMode) {}
    private final Environment env;
    private final ObjectMapper mapper;
    private final IntegrationHealthRepository database;
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).version(HttpClient.Version.HTTP_1_1).build();
    public IntegrationProbeGateway(Environment env,ObjectMapper mapper,IntegrationHealthRepository database){
        this.env=env;this.mapper=mapper;this.database=database;
    }
    public Outcome database(){
        try{return new Outcome(database.available(),false,null,Map.of());}
        catch(Exception failure){return new Outcome(false,false,"DATABASE_UNAVAILABLE",Map.of());}
    }
    public Outcome bridge(){
        try{
            String raw=property("app.comms.url","APP_COMMS_URL","COMMS_SERVICE_URL");
            String key=property("app.comms.token","COMMS_SERVICE_TOKEN","APP_COMMS_TOKEN");
            if(raw.isBlank()||key.isBlank())return failure("MISSING_CONFIGURATION");
            URI base=URI.create(raw.strip());
            String host=Objects.toString(base.getHost(),"");
            boolean loopback=host.equals("localhost")||host.matches("127(?:\\.\\d{1,3}){3}")||host.equals("[::1]")||host.equals("::1");
            if(base.getRawUserInfo()!=null||base.getRawQuery()!=null||base.getRawFragment()!=null||host.isBlank()
                    ||!("https".equalsIgnoreCase(base.getScheme())||("http".equalsIgnoreCase(base.getScheme())&&loopback)))
                return failure("INVALID_CONFIGURATION");
            URI uri=URI.create(raw.strip().replaceAll("/+$","")+"/api/v1/channels/status");
            var accepted=send(uri,key);
            if(accepted.code==401)return failure("SERVICE_AUTHENTICATION_FAILED");
            if(accepted.code==403)return failure(accepted.html?"UPSTREAM_ACCESS_BLOCKED":"SERVICE_AUTHENTICATION_FAILED");
            if(accepted.code!=200)return failure("SERVICE_HTTP_ERROR");
            JsonNode body=mapper.readTree(accepted.body);
            JsonNode channels=body.path("channels");
            Map<String,Channel> safe=new LinkedHashMap<>();
            for(String name:List.of("email","whatsapp")){
                JsonNode node=channels.path(name);
                String status=node.path("status").asText();
                if(!node.path("enabled").isBoolean()||!Set.of("DISABLED","SIMULATION","UNCONFIGURED","CONFIGURED_REAL").contains(status))
                    return failure("INVALID_RESPONSE");
                boolean enabled=node.path("enabled").asBoolean();
                boolean complete=node.path("configurationComplete").asBoolean(false);
                if((!enabled&&!status.equals("DISABLED"))||(enabled&&status.equals("DISABLED"))
                        ||(status.equals("CONFIGURED_REAL")&&!complete))return failure("INVALID_RESPONSE");
                String mode=node.path("effectiveMode").asText("UNKNOWN");
                if(!Set.of("SANDBOX","PRODUCTION","SIMULATION").contains(mode))mode="UNKNOWN";
                safe.put(name,new Channel(enabled,status,complete,mode));
            }
            // Health endpoints are public; a successful health GET cannot verify the key.
            // Verify that the same protected route rejects a request WITHOUT the key.
            var rejected=send(uri,null);
            if(rejected.code!=401&&rejected.code!=403)return failure("BRIDGE_AUTH_NOT_ENFORCED");
            if(rejected.html)return failure("UPSTREAM_ACCESS_BLOCKED");
            return new Outcome(true,true,null,Map.copyOf(safe));
        }catch(com.fasterxml.jackson.core.JsonProcessingException malformed){return failure("INVALID_RESPONSE");}
        catch(java.net.http.HttpTimeoutException timeout){return failure("CHECK_TIMEOUT");}
        catch(InterruptedException canceled){Thread.currentThread().interrupt();return failure("CHECK_INTERRUPTED");}
        catch(Exception unavailable){return failure("SERVICE_UNREACHABLE");}
    }
    private record Response(int code,byte[] body,boolean html) {}
    private Response send(URI uri,String key) throws Exception {
        var request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(3)).GET();
        if(key!=null)request.header("X-Service-Key",key);
        var response=client.send(request.build(),HttpResponse.BodyHandlers.ofInputStream());
        try(InputStream input=response.body()){
            byte[] content=input.readNBytes(65_537);
            if(content.length>65_536)throw new IllegalArgumentException("Oversized status response");
            boolean html=response.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT).contains("text/html");
            return new Response(response.statusCode(),content,html);
        }
    }
    private Outcome failure(String code){return new Outcome(false,false,code,Map.of());}
    private String property(String... keys){
        for(String key:keys){String value=env.getProperty(key);if(value!=null&&!value.isBlank())return value;}
        return "";
    }
    public void close(){client.shutdownNow();}
}
