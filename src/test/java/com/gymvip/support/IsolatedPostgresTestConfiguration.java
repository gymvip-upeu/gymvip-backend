package com.gymvip.support;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import javax.sql.DataSource;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Validates the isolated datasource before Flyway can create or change a schema. */
@TestConfiguration(proxyBeanMethods = false)
public class IsolatedPostgresTestConfiguration {
    @Bean
    @Primary
    FlywayMigrationStrategy isolatedPostgresMigration(Environment env, DataSource source) {
        return flyway -> {
            // Validate before migrate() can open a connection or create/change a schema.
            String schema = "gymvip_test_jorge";
            if (!"gymvip-backend-test".equals(env.getProperty("spring.application.name"))) {
                throw new IllegalStateException("Isolated PostgreSQL fixtures require the test application.");
            }
            if (!schema.equals(env.getProperty("TEST_DB_SCHEMA", schema))
                    || !schema.equals(env.getProperty("spring.datasource.hikari.schema"))
                    || !schema.equals(env.getProperty("spring.jpa.properties.hibernate.default_schema"))
                    || !schema.equals(flyway.getConfiguration().getDefaultSchema())
                    || !Arrays.equals(new String[]{schema}, flyway.getConfiguration().getSchemas())) {
                throw new IllegalStateException("Isolated tests require the isolated gymvip_test_jorge schema.");
            }
            String url = env.getProperty("spring.datasource.url", "");
            String separateFlywayUrl = env.getProperty("spring.flyway.url", "");
            if (!separateFlywayUrl.isBlank() || !(source instanceof HikariDataSource pool)
                    || !url.equals(pool.getJdbcUrl())) {
                throw new IllegalStateException("Isolated tests require one shared local test datasource.");
            }
            URI destination;
            try {
                if (!url.startsWith("jdbc:postgresql://")) throw new IllegalArgumentException();
                destination = URI.create(url.substring("jdbc:".length()));
                String query = URLDecoder.decode(destination.getRawQuery() == null ? "" : destination.getRawQuery(),
                        StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
                if (destination.getUserInfo() != null || destination.getHost() == null
                        || !List.of("localhost", "127.0.0.1", "[::1]", "::1").contains(destination.getHost())
                        || Arrays.stream(query.split("&")).anyMatch(part -> part.split("=", 2)[0].equals("currentschema"))) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException invalid) {
                throw new IllegalStateException("Isolated tests require a loopback PostgreSQL URL without currentSchema.");
            }
            flyway.migrate();
            try (var connection = source.getConnection(); var statement = connection.createStatement();
                 var result = statement.executeQuery("SELECT current_schema()")) {
                if (!"PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())
                        || !result.next() || !schema.equals(result.getString(1))) {
                    throw new IllegalStateException("Isolated tests require PostgreSQL in the isolated test schema.");
                }
            } catch (java.sql.SQLException unavailable) {
                throw new IllegalStateException("The isolated test database could not be verified.");
            }
        };
    }
}
