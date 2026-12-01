package com.gymvip.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.dto.IntegrationDiagnostics.*;
import com.gymvip.enums.IntegrationState;
import com.gymvip.exception.TooManyRequestsException;
import com.gymvip.integration.AzureInfrastructureEvidence;
import com.gymvip.integration.IntegrationProbeGateway;
import com.gymvip.repository.IntegrationHealthRepository;
import com.gymvip.util.DeploymentRevision;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ResourceLoader;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** Configuration is passive; only an explicit operator check performs bounded I/O. */
@Service
public class IntegrationDiagnosticsService implements AutoCloseable {
    private static final Duration VALIDITY=Duration.ofMinutes(5);
    private static final Set<String> BRIDGE=Set.of("comms","email","whatsapp");
    private static final Map<String,String> LABELS=new LinkedHashMap<>();
    static {
        LABELS.put("database","PostgreSQL");LABELS.put("comms","Microservicio de comunicaciones");
        LABELS.put("whatsapp","WhatsApp Business");LABELS.put("email","Correo · Resend / SMTP");
        LABELS.put("culqi","Culqi");LABELS.put("fcm","Firebase Cloud Messaging");
        LABELS.put("apiperudev","ApiPeruDev DNI / RUC");LABELS.put("sentry-web","Sentry · Portal web");
        LABELS.put("sentry-backend","Sentry · Backend");LABELS.put("azure","Azure · Piloto");
    }
    private final Environment env;
    private final Clock clock;
    private final IntegrationProbeGateway probes;
    private final AzureInfrastructureEvidence azure;
    private final Map<String,Provider> checked=new HashMap<>();
    private final Map<String,Instant> limited=new HashMap<>();
    private final Deque<History> history=new ArrayDeque<>();
    private final ThreadPoolExecutor workers=new ThreadPoolExecutor(0,2,15,TimeUnit.SECONDS,
            new SynchronousQueue<>(),task->{var thread=new Thread(task,"integration-probe");thread.setDaemon(true);return thread;},
            new ThreadPoolExecutor.AbortPolicy());

    @Autowired
    public IntegrationDiagnosticsService(Environment env,IntegrationHealthRepository db,ObjectMapper json,ResourceLoader resources){
        this(env,db,json,resources,Clock.systemUTC());
    }
    public IntegrationDiagnosticsService(Environment env,JdbcTemplate jdbc,ObjectMapper json,ResourceLoader resources,Clock clock){
        this(env,new IntegrationHealthRepository(jdbc),json,resources,clock);
    }
    private IntegrationDiagnosticsService(Environment env,IntegrationHealthRepository db,ObjectMapper json,ResourceLoader resources,Clock clock){
        this.env=env;this.clock=clock;this.probes=new IntegrationProbeGateway(env,json,db);
        this.azure=AzureInfrastructureEvidence.read(env,resources,json);
    }
    public Snapshot snapshot(){
        Instant now=clock.instant();
        var providers=baseline(now);
        List<History> recent;
        Instant expiry=now.plusSeconds(60);
        synchronized(this){
            for(var entry:checked.entrySet()){
                Provider p=entry.getValue();Instant until=p.checkedAt().plus(VALIDITY);
                if(until.isBefore(expiry))expiry=until;
                if(!until.isAfter(now))p=new Provider(p.id(),p.label(),IntegrationState.NO_VERIFICADO,p.environment(),
                        p.configured(),"NO_VERIFICADO","NO_VERIFICADO",p.checkedAt(),p.lastSuccessfulAt(),p.latencyMs(),
                        "EVIDENCE_EXPIRED","La comprobación anterior caducó; no implica una caída.",p.correlationId(),
                        "Repite la comprobación activa.",p.evidence(),p.deployedRevision(),p.activeCheckSupported());
                providers.put(entry.getKey(),p);
            }
            recent=List.copyOf(history);
        }
        return new Snapshot(runtime(),List.copyOf(providers.values()),now,UUID.randomUUID().toString(),expiry,recent);
    }
    public Snapshot check(String provider){
        if(!LABELS.containsKey(provider))throw new IllegalArgumentException("Proveedor de diagnóstico no reconocido.");
        Instant now=clock.instant();String key=BRIDGE.contains(provider)?"comms":provider;
        synchronized(this){
            Instant last=limited.get(key);
            if(last!=null&&last.plusSeconds(30).isAfter(now))throw new TooManyRequestsException("Espera antes de repetir esta comprobación.",30);
            limited.put(key,now);
        }
        // Configuration-only integrations require separately authorized evidence of
        // delivery, event receipt, lookup or sandbox payment. Never do that here.
        if(!BRIDGE.contains(provider)&&!provider.equals("database"))return snapshot();
        long started=System.nanoTime();
        IntegrationProbeGateway.Outcome outcome;
        Future<IntegrationProbeGateway.Outcome> pending=null;
        try{
            Callable<IntegrationProbeGateway.Outcome> operation=provider.equals("database")?probes::database:probes::bridge;
            pending=workers.submit(operation);
            outcome=pending.get(5,TimeUnit.SECONDS);
        }catch(InterruptedException interrupted){
            Thread.currentThread().interrupt();if(pending!=null)pending.cancel(true);
            outcome=new IntegrationProbeGateway.Outcome(false,false,"CHECK_INTERRUPTED",Map.of());
        }catch(Exception timeoutOrBusy){
            if(pending!=null)pending.cancel(true);
            outcome=new IntegrationProbeGateway.Outcome(false,false,"CHECK_TIMEOUT",Map.of());
        }
        long latency=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started);
        Instant at=clock.instant();String correlation=UUID.randomUUID().toString();
        synchronized(this){
            var base=baseline(at);
            if(provider.equals("database")){
                record(base.get("database"),outcome.available()?IntegrationState.OPERATIVO:IntegrationState.NO_DISPONIBLE,
                        outcome.available()?"VERIFICADO":"NO_VERIFICADO",outcome.available()?"VERIFICADO":"NO_VERIFICADO",
                        at,latency,outcome.available()?null:Objects.requireNonNullElse(outcome.errorCode(),"DATABASE_UNAVAILABLE"),
                        correlation,outcome.available(),List.of("SELECT 1; no verifica por sí solo migraciones ni TLS de sesión."));
            }else if(outcome.available()&&outcome.authenticated()){
                record(base.get("comms"),IntegrationState.OPERATIVO,"VERIFICADO","VERIFICADO",at,latency,null,correlation,true,
                        List.of("Ruta de canales aceptó la clave y rechazó la misma petición sin clave.","No se enviaron mensajes."));
                for(String channel:List.of("email","whatsapp")){
                    var config=outcome.channels().get(channel);
                    var state=switch(config.status()){
                        case "SIMULATION"->IntegrationState.SIMULACION;
                        case "CONFIGURED_REAL"->"SANDBOX".equals(config.effectiveMode())?IntegrationState.SANDBOX:IntegrationState.CONFIGURADO;
                        default->IntegrationState.NO_CONFIGURADO;
                    };
                    Provider original=base.get(channel);
                    original=new Provider(original.id(),original.label(),original.state(),original.environment(),config.configurationComplete(),
                            original.availability(),original.authentication(),null,null,null,null,null,null,original.recommendedAction(),
                            original.evidence(),original.deployedRevision(),true);
                    record(original,state,"NO_VERIFICADO","NO_VERIFICADO",at,latency,null,correlation,false,
                            List.of("Configuración declarada por el microservicio autenticado.","No acredita autenticación del proveedor ni recepción de mensajes."));
                }
            }else{
                String code=Objects.requireNonNullElse(outcome.errorCode(),"SERVICE_UNREACHABLE");
                IntegrationState state=switch(code){
                    case "MISSING_CONFIGURATION"->IntegrationState.NO_CONFIGURADO;
                    case "INVALID_CONFIGURATION","INVALID_RESPONSE","BRIDGE_AUTH_NOT_ENFORCED"->IntegrationState.ERROR_CONFIGURACION;
                    case "SERVICE_AUTHENTICATION_FAILED"->IntegrationState.ERROR_AUTENTICACION;
                    case "UPSTREAM_ACCESS_BLOCKED"->IntegrationState.NO_VERIFICABLE;
                    default->IntegrationState.NO_DISPONIBLE;
                };
                record(base.get("comms"),state,"NO_VERIFICADO","NO_VERIFICADO",at,latency,code,correlation,false,List.of("No se acreditó el puente autenticado."));
                for(String channel:List.of("email","whatsapp"))record(base.get(channel),IntegrationState.NO_VERIFICADO,
                        "NO_VERIFICADO","NO_VERIFICADO",at,latency,"BRIDGE_UNVERIFIED",correlation,false,
                        List.of("No se atribuye el fallo del puente al proveedor externo."));
            }
        }
        return snapshot();
    }
    private void record(Provider base,IntegrationState state,String availability,String authentication,Instant at,long latency,
                        String code,String correlation,boolean success,List<String> evidence){
        Provider previous=checked.get(base.id());
        Instant successful=success?at:previous==null?null:previous.lastSuccessfulAt();
        var provider=new Provider(base.id(),base.label(),state,base.environment(),base.configured(),availability,authentication,
                at,successful,latency,code,code==null?null:message(code),correlation,base.recommendedAction(),evidence,
                base.deployedRevision(),base.activeCheckSupported());
        checked.put(base.id(),provider);
        history.addFirst(new History(base.id(),state,at,code,correlation));
        while(history.size()>30)history.removeLast();
    }
    private Map<String,Provider> baseline(Instant now){
        Map<String,Provider> result=new LinkedHashMap<>();
        boolean db=present("spring.datasource.url","DB_JDBC_URL");
        result.put("database",base("database",db?IntegrationState.CONFIGURADO:IntegrationState.NO_CONFIGURADO,db,
                "Comprueba la conexión; valida Flyway/TLS por separado."));
        boolean bridge=present("app.comms.url","APP_COMMS_URL","COMMS_SERVICE_URL")&&present("app.comms.token","COMMS_SERVICE_TOKEN","APP_COMMS_TOKEN");
        result.put("comms",base("comms",bridge?IntegrationState.CONFIGURADO:IntegrationState.NO_CONFIGURADO,bridge,
                "Comprueba la ruta protegida, no solo /health."));
        for(String channel:List.of("whatsapp","email"))result.put(channel,base(channel,IntegrationState.NO_VERIFICADO,null,
                "Comprueba el puente; entrega y credencial del proveedor requieren una prueba autorizada aparte."));
        String key=property("CULQI_SECRET_KEY");boolean culqi=!key.isBlank();
        IntegrationState payment=!culqi?IntegrationState.NO_CONFIGURADO:key.startsWith("sk_test_")?IntegrationState.SANDBOX:IntegrationState.CONFIGURADO;
        if(culqi&&(!key.startsWith("sk_test_")&&!key.startsWith("sk_live_")))payment=IntegrationState.ERROR_CONFIGURACION;
        result.put("culqi",base("culqi",payment,culqi,"Usa sandbox, conserva CULQI_LIVE_ENABLED=false y prueba webhook/conciliación sin cobros reales."));
        boolean fcm=present("FIREBASE_PROJECT_ID")&&present("FIREBASE_SERVICE_ACCOUNT_BASE64");
        result.put("fcm",base("fcm",fcm?IntegrationState.CONFIGURADO:IntegrationState.NO_CONFIGURADO,fcm,
                "Valida inicialización, permiso y recepción en Android físico; no se realiza envío desde diagnóstico."));
        boolean api=present("app.apiperudev.token","APIPERUDEV_TOKEN");
        result.put("apiperudev",base("apiperudev",api?IntegrationState.CONFIGURADO:IntegrationState.NO_CONFIGURADO,api,
                "DNI/RUC exigen documento autorizado y cuota; el diagnóstico no hace consultas."));
        result.put("sentry-web",base("sentry-web",IntegrationState.NO_VERIFICABLE,null,"Verifica DSN público, release y evento saneado en el build del portal activo."));
        boolean sentry=present("SENTRY_DSN");
        result.put("sentry-backend",base("sentry-backend",sentry?IntegrationState.CONFIGURADO:IntegrationState.NO_CONFIGURADO,sentry,
                "Revisa inicialización y un evento técnico autorizado; presencia de DSN no confirma recepción."));
        var state=azure.current(now)?IntegrationState.APROVISIONADO:IntegrationState.NO_VERIFICABLE;
        List<String> evidence=azure.provisioned()?List.of("APROVISIONADO observado por consulta ARM autorizada: "+azure.observedAt(),
                "Vigencia: "+azure.expiresAt(),"No acredita HTTP, PostgreSQL ni entrega; no es el backend activo por existir recursos.")
                :List.of("No existe evidencia de infraestructura autorizada disponible en este build; no significa que no haya recursos.");
        result.put("azure",new Provider("azure",LABELS.get("azure"),state,"AZURE_PILOT",azure.provisioned()?true:null,
                "NO_VERIFICADO","NO_VERIFICADO",azure.observedAt(),null,null,azure.current(now)?null:"INFRASTRUCTURE_EVIDENCE_UNAVAILABLE",
                azure.current(now)?null:"La evidencia no existe o caducó; se requiere comprobación autorizada.",null,
                "Actualiza evidencia ARM desde CI/operador autorizado sin crear recursos ni ampliar firewall.",evidence,azure.revision(),false));
        return result;
    }
    private Provider base(String id,IntegrationState state,Boolean configured,String action){
        return new Provider(id,LABELS.get(id),state,componentEnvironment(id),configured,"NO_VERIFICADO","NO_VERIFICADO",null,null,null,
                null,null,null,action,List.of("Configuración pasiva; no se consultó un proveedor externo."),runtime().revision(),
                id.equals("database")||BRIDGE.contains(id));
    }
    private String componentEnvironment(String id){
        if(id.equals("sentry-web"))return "PORTAL_WEB_NO_VERIFICADO";
        if(BRIDGE.contains(id)){
            try{
                String host=Objects.toString(java.net.URI.create(property("app.comms.url","APP_COMMS_URL","COMMS_SERVICE_URL")).getHost(),"");
                if(host.endsWith(".azurecontainerapps.io"))return "AZURE_PILOT";
                if(host.endsWith(".onrender.com"))return "RENDER";
                if(!host.isBlank())return "LOCAL_U_OTRO";
            }catch(IllegalArgumentException invalid){return "NO_VERIFICADO";}
        }
        return runtime().platform();
    }
    private RuntimeEnvironment runtime(){
        String platform=present("CONTAINER_APP_REVISION")?"AZURE_CONTAINER_APPS":present("RENDER")?"RENDER":"LOCAL_U_OTRO";
        Map<String,String> values=new HashMap<>();
        for(String key:List.of("RENDER_GIT_COMMIT","GITHUB_SHA","APP_GIT_COMMIT"))values.put(key,property(key));
        return new RuntimeEnvironment(platform,DeploymentRevision.resolve(values));
    }
    private boolean present(String... keys){return !property(keys).isBlank();}
    private String property(String... keys){for(String key:keys){String value=env.getProperty(key);if(value!=null&&!value.isBlank())return value;}return "";}
    private String message(String code){return switch(code){
        case "SERVICE_AUTHENTICATION_FAILED"->"El servicio rechazó la credencial interna. Revisa su configuración autorizada.";
        case "UPSTREAM_ACCESS_BLOCKED"->"Un intermediario impide verificar el servicio; no se atribuye al RBAC de la aplicación.";
        case "BRIDGE_AUTH_NOT_ENFORCED"->"La ruta de canales no rechazó la petición sin clave.";
        case "INVALID_CONFIGURATION","MISSING_CONFIGURATION"->"La configuración del servicio está incompleta o no es válida.";
        case "INVALID_RESPONSE"->"La respuesta de estado no coincide con el contrato esperado.";
        case "BRIDGE_UNVERIFIED"->"No se verificó el puente. La disponibilidad del proveedor sigue sin comprobarse.";
        default->"No se pudo completar la comprobación dentro de los límites configurados.";
    };}
    @jakarta.annotation.PreDestroy
    public void close(){workers.shutdownNow();probes.close();}
}
