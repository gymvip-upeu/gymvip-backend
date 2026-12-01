package com.gymvip.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Read-only health check; does not inspect member or financial records. */
@Repository
public class IntegrationHealthRepository {
    private final JdbcTemplate jdbc;
    public IntegrationHealthRepository(JdbcTemplate jdbc){this.jdbc=jdbc;}
    public boolean available(){
        return Boolean.TRUE.equals(jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Boolean>)connection->{
            try(var statement=connection.createStatement()){
                statement.setQueryTimeout(3);
                try(var result=statement.executeQuery("SELECT 1")){
                    return result.next()&&result.getInt(1)==1;
                }
            }
        }));
    }
}
