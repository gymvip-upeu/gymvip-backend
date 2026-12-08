package com.gymvip.support;

import com.gymvip.security.TenantScopeResolver;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/** Public synthetic actors for integration tests, never application bootstrap accounts. */
public final class IsolatedStaffFixtures {
    private IsolatedStaffFixtures() {}

    public static void ensure(ApplicationContext context) {
        if (!"gymvip-backend-test".equals(context.getEnvironment().getProperty("spring.application.name")))
            throw new IllegalStateException("Staff fixtures require the isolated test application.");
        var jdbc=context.getBean(JdbcTemplate.class);
        if (!"gymvip_test_jorge".equals(jdbc.queryForObject("SELECT current_schema()",String.class)))
            throw new IllegalStateException("Staff fixtures require the isolated test schema.");
        var encoder=context.getBean(PasswordEncoder.class);
        var tx=new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.executeWithoutResult(ignored->{
            staff(jdbc,encoder,"admin@vipcenterfit.pe","Admin123!","ADMIN_EMPRESA",false);
            staff(jdbc,encoder,"gerente@vipcenterfit.pe","Gerente123!","GERENTE",false);
            staff(jdbc,encoder,"recepcion@vipcenterfit.pe","Recepcion123!","RECEPCION",false);
            staff(jdbc,encoder,"superadmin@gymvip.pe","SuperAdmin123!","SUPER_ADMIN",true);
        });
    }

    private static void staff(JdbcTemplate jdbc,PasswordEncoder encoder,String email,String password,String role,boolean platform) {
        UUID id=UUID.nameUUIDFromBytes(("gymvip-v7-test:"+email).getBytes(StandardCharsets.UTF_8));
        UUID organization=platform?null:TenantScopeResolver.DEFAULT_ORG_ID;
        UUID branch=platform?null:TenantScopeResolver.DEFAULT_BRANCH_ID;
        var existing=jdbc.query("SELECT id,password_hash,status,organization_id,primary_branch_id,mfa_enabled,must_change_password FROM accounts WHERE email=?",
                (r,n)->new Object[]{r.getObject(1,UUID.class),r.getString(2),r.getString(3),r.getObject(4,UUID.class),
                        r.getObject(5,UUID.class),r.getBoolean(6),r.getBoolean(7)},email);
        if (existing.isEmpty()) {
            jdbc.update("INSERT INTO accounts(id,email,password_hash,status,organization_id,primary_branch_id) VALUES(?,?,?,'ACTIVO',?,?)",
                    id,email,encoder.encode(password),organization,branch);
            jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES(?,?)",id,role);
            return;
        }
        var row=existing.getFirst();
        if (!id.equals(row[0]) || !encoder.matches(password,(String)row[1]) || !"ACTIVO".equals(row[2])
                || !java.util.Objects.equals(organization,row[3]) || !java.util.Objects.equals(branch,row[4])
                || (boolean)row[5] || (boolean)row[6]
                || !List.of(role).equals(jdbc.queryForList("SELECT role_id FROM account_roles WHERE account_id=? ORDER BY role_id",String.class,id)))
            throw new IllegalStateException("An existing account is not the expected isolated staff fixture; refusing to reassign it.");
    }
}
