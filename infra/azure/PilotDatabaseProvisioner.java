import java.sql.*;
import java.util.Map;

/** Provision only the two new Azure pilot databases; never a production/Render URL. */
class PilotDatabaseProvisioner {
    static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing " + key);
        return value;
    }
    static String url(String host, String database) {
        return "jdbc:postgresql://" + host + ":5432/" + database
            + "?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory&connectTimeout=15&socketTimeout=30";
    }
    public static void main(String[] args) throws Exception {
        String host = required("GYMVIP_PILOT_HOST");
        if (!host.matches("pg-gymvip-pilot-[a-f0-9]{7}\\.postgres\\.database\\.azure\\.com"))
            throw new IllegalArgumentException("Refusing a non-pilot database host");
        String ownerPassword = required("GYMVIP_PILOT_OWNER_PASSWORD");
        Map<String,String> roles = Map.of(
            "gymvip_pilot_core", required("GYMVIP_PILOT_CORE_PASSWORD"),
            "gymvip_pilot_comms", required("GYMVIP_PILOT_COMMS_PASSWORD"));
        try (Connection c = DriverManager.getConnection(url(host,"postgres"), "pilot_owner", ownerPassword)) {
            c.setAutoCommit(false);
            for (var entry : roles.entrySet()) {
                boolean exists;
                try (PreparedStatement p = c.prepareStatement("SELECT EXISTS(SELECT 1 FROM pg_roles WHERE rolname=?)")) {
                    p.setString(1, entry.getKey());
                    try (ResultSet rs = p.executeQuery()) { rs.next(); exists = rs.getBoolean(1); }
                }
                try (Statement s = c.createStatement()) {
                    // Names come exclusively from the fixed map; passwords are safely SQL-quoted.
                    if (!exists) s.execute("CREATE ROLE " + entry.getKey() + " LOGIN PASSWORD '" + entry.getValue().replace("'", "''") + "'");
                    s.execute("REVOKE ALL ON DATABASE " + entry.getKey() + " FROM PUBLIC");
                    s.execute("GRANT CONNECT,CREATE,TEMPORARY ON DATABASE " + entry.getKey() + " TO " + entry.getKey());
                }
            }
            c.commit();
        }
        for (var entry : roles.entrySet()) {
            try (Connection c = DriverManager.getConnection(url(host,entry.getKey()), "pilot_owner", ownerPassword);
                 Statement s = c.createStatement()) {
                s.execute("REVOKE ALL ON SCHEMA public FROM PUBLIC");
                s.execute("GRANT USAGE,CREATE ON SCHEMA public TO " + entry.getKey());
            }
            try (Connection c = DriverManager.getConnection(url(host,entry.getKey()), entry.getKey(), entry.getValue());
                 Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT 1")) {
                if (!rs.next()) throw new IllegalStateException("Pilot service connection failed");
            }
            System.out.println("PILOT_DATABASE_READY=" + entry.getKey());
        }
    }
}
