package com.gymvip.security;

import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

/** Opt-in cross-repository browser acceptance: run explicitly with -Dtest=AuthenticatedScreensAcceptance. */
class AuthenticatedScreensAcceptance extends AuthenticatedAcceptanceFixture {
    @Test void browserLogsInAndExercisesRealAdministrativeScreens() throws Exception {
        Path backend=Path.of("").toRealPath(),frontend=backend.resolve("../gymvip-frontend").normalize().toRealPath();
        assertEquals(backend.getParent(),frontend.getParent());
        Path script=frontend.resolve("scripts/qa-authenticated-administration.mjs");
        assertTrue(Files.isRegularFile(script),"The official frontend acceptance script is required");
        UUID target=actor("RECEPCION",company,branch);
        jdbc.update("UPDATE accounts SET first_name='Synthetic UI target',last_name='Acceptance' WHERE id=?",target);
        var actors=new ArrayList<Map<String,Object>>();
        for(String role:List.of("ADMIN_EMPRESA","GERENTE_SEDE","SUPER_ADMIN","RECEPCION")){
            UUID id=actor(role,company,branch);var entry=new HashMap<String,Object>();
            entry.put("id",id);entry.put("role",role);entry.put("email",emails.get(id));entry.put("secret",secrets.getOrDefault(id,""));actors.add(entry);
        }
        Path log=backend.resolve("target/v7-authenticated-screens-node.log");
        var builder=new ProcessBuilder("node",script.toString()).directory(frontend.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        var inherited=new HashMap<>(builder.environment());builder.environment().clear();
        Set<String> allowed=Set.of("SYSTEMROOT","WINDIR","TEMP","TMP","COMSPEC","PATHEXT","PATH","USERPROFILE","APPDATA","LOCALAPPDATA","HOMEDRIVE","HOMEPATH","PROGRAMFILES","PROGRAMFILES(X86)","PROGRAMW6432");
        inherited.forEach((key,value)->{if(allowed.contains(key.toUpperCase(Locale.ROOT)))builder.environment().put(key,value);});
        builder.environment().put("QA_API_BASE_URL","http://127.0.0.1:"+port);
        builder.environment().put("QA_ACTORS",json.writeValueAsString(actors));
        builder.environment().put("QA_PASSWORD",PASSWORD);
        builder.environment().put("QA_COMPANY",company.toString());
        builder.environment().put("QA_FOREIGN_COMPANY",foreign.toString());
        builder.environment().put("QA_TARGET",target.toString());
        builder.environment().put("QA_TARGET_EMAIL",emails.get(target));
        Process process=builder.start();
        try {
            assertTrue(process.waitFor(420,TimeUnit.SECONDS),"Browser acceptance exceeded its bounded timeout");
            assertEquals(0,process.exitValue(),"Real browser acceptance failed; inspect the sanitized local Node report");
        } finally {
            // Only descendants of this QA process; never terminate existing user browsers.
            process.descendants().forEach(ProcessHandle::destroy);
            if(process.isAlive()){process.destroy();if(!process.waitFor(10,TimeUnit.SECONDS))process.destroyForcibly();}
        }
    }
}
