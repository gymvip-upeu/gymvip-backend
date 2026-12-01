import java.sql.*;
import java.util.Map;

/** Read-only checks of the two isolated pilot databases; no customer rows. */
class VerifyAzurePilotDatabase {
    public static void main(String[] args) throws Exception {
        String host=System.getenv("GYMVIP_PILOT_HOST");
        if(host==null || !host.matches("pg-gymvip-pilot-[a-f0-9]{7}\\.postgres\\.database\\.azure\\.com"))
            throw new IllegalArgumentException("Refusing a non-pilot database host");
        for(var item:Map.of("gymvip_pilot_core","GYMVIP_PILOT_CORE_PASSWORD","gymvip_pilot_comms","GYMVIP_PILOT_COMMS_PASSWORD").entrySet()){
            String database=item.getKey(),other=database.endsWith("core")?"gymvip_pilot_comms":"gymvip_pilot_core";
            String password=System.getenv(item.getValue());
            if(password==null || password.isBlank())throw new IllegalArgumentException("Missing pilot credential");
            String url="jdbc:postgresql://"+host+":5432/"+database+"?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory&connectTimeout=15&socketTimeout=30";
            try(Connection c=DriverManager.getConnection(url,database,password)){
                c.setReadOnly(true);
                try(Statement s=c.createStatement();ResultSet r=s.executeQuery("SELECT ssl FROM pg_stat_ssl WHERE pid=pg_backend_pid()")){
                    if(!r.next() || !r.getBoolean(1))throw new IllegalStateException("TLS not established");
                }
                try(Statement s=c.createStatement();ResultSet r=s.executeQuery("SELECT rolsuper,rolcreaterole,rolcreatedb FROM pg_roles WHERE rolname=current_user")){
                    if(!r.next() || r.getBoolean(1)||r.getBoolean(2)||r.getBoolean(3))throw new IllegalStateException("Pilot service role is privileged");
                }
                try(PreparedStatement p=c.prepareStatement("SELECT has_database_privilege(current_user,?,'CONNECT')")){
                    p.setString(1,other);try(ResultSet r=p.executeQuery()){r.next();if(r.getBoolean(1))throw new IllegalStateException("Cross-database CONNECT allowed");}
                }
                String table=database.endsWith("core")?"public.flyway_schema_history":"comms.flyway_schema_history_comms";
                int expected=database.endsWith("core")?56:4;
                try(Statement s=c.createStatement();ResultSet r=s.executeQuery("SELECT max(version::integer),bool_and(success) FROM "+table+" WHERE version IS NOT NULL")){
                    if(!r.next()||r.getInt(1)!=expected||!r.getBoolean(2))throw new IllegalStateException("Unexpected migration state");
                    System.out.println("PILOT_DATABASE_VERIFIED="+database+";flyway="+r.getInt(1)+";tls=true;privileged=false;crossConnect=false");
                }
            }
        }
    }
}
