package com.gymvip.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ResourceLoader;
import java.time.*;

/** Trusted build/operator artifact, never an ARM credential or a browser submission. */
public record AzureInfrastructureEvidence(boolean provisioned,Instant observedAt,Instant expiresAt,String revision) {
    public boolean current(Instant now){
        return provisioned&&observedAt!=null&&expiresAt!=null&&!observedAt.isAfter(now.plusSeconds(300))
                &&expiresAt.isAfter(now)&&!expiresAt.isAfter(observedAt.plus(Duration.ofHours(24)));
    }
    public static AzureInfrastructureEvidence read(Environment env,ResourceLoader resources,ObjectMapper json){
        String location=env.getProperty("GYMVIP_AZURE_EVIDENCE_LOCATION","classpath:integrations/azure-pilot-evidence.json");
        // A passive GET must never fetch HTTP resources or arbitrary provider URLs.
        if(!location.startsWith("classpath:")&&!location.startsWith("file:"))return missing();
        try(var input=resources.getResource(location).getInputStream()){
            byte[] bytes=input.readNBytes(16_385);
            if(bytes.length>16_384)return missing();
            var node=json.readTree(bytes);
            if(!"ARM_AUTHORIZED_READ_ONLY".equals(node.path("source").asText())
                    ||node.path("resourceCount").asInt()!=9||node.path("apps").asInt()!=2)return missing();
            var observed=Instant.parse(node.path("observedAt").asText());
            var expires=Instant.parse(node.path("expiresAt").asText());
            if(!expires.isAfter(observed)||expires.isAfter(observed.plus(Duration.ofHours(24))))return missing();
            String revision=node.path("revision").asText("unknown");
            if(!revision.matches("[a-fA-F0-9]{7,40}"))revision="unknown";
            return new AzureInfrastructureEvidence(true,observed,expires,revision);
        }catch(Exception absentOrInvalid){return missing();}
    }
    private static AzureInfrastructureEvidence missing(){return new AzureInfrastructureEvidence(false,null,null,"unknown");}
}
