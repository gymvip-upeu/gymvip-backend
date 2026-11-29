package com.gymvip.features.health;

import com.gymvip.features.health.application.DeploymentRevision;
import com.gymvip.features.health.api.HealthController;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import javax.sql.DataSource;
import java.sql.*;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DeploymentHealthTest {
    private static final String CURRENT="58c2cac8e47b1a66fb638b81a8d8d67392df3a7d";
    private static final String OLD="65166c21c0cfd3a70bb1c9d3bf705a62dda7c54d";
    @Test void renderRevisionCannotBeHiddenByStaleManualValue() {
        assertEquals(CURRENT,DeploymentRevision.resolve(Map.of("RENDER_GIT_COMMIT",CURRENT,"APP_GIT_COMMIT",OLD)));
    }
    @Test void blankOrInvalidProviderValueFallsBackWithoutDisclosingArbitraryConfiguration() {
        assertEquals(OLD,DeploymentRevision.resolve(Map.of("RENDER_GIT_COMMIT","  ","APP_GIT_COMMIT",OLD)));
        assertEquals("unknown",DeploymentRevision.resolve(Map.of("APP_GIT_COMMIT","not-a-revision")));
    }
    @Test void readinessUsesLocalStatementTimeoutWithoutChangingSharedJdbcTemplate() throws Exception {
        DataSource ds=mock(DataSource.class);
        Connection connection=mock(Connection.class);
        Statement statement=mock(Statement.class);
        ResultSet result=mock(ResultSet.class);
        when(ds.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery("SELECT 1")).thenReturn(result);
        when(result.next()).thenReturn(true);
        when(result.getInt(1)).thenReturn(1);
        JdbcTemplate jdbc=new JdbcTemplate(ds);jdbc.setQueryTimeout(17);
        var response=new HealthController(jdbc).readiness();
        assertEquals("UP",response.getBody().get("database"));
        assertEquals(17,jdbc.getQueryTimeout());
        verify(statement).setQueryTimeout(3);
        verify(statement).close();verify(result).close();
        assertEquals("no-store",response.getHeaders().getCacheControl());
    }
}
