package com.gymvip.util;

import org.junit.jupiter.api.*;
import java.sql.*;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class PilotDataMigrationPostgresTest {
    Connection source,target;
    String ss,ts,backupName;
    final String sourceAccount="11111111-1111-4111-8111-111111111111";
    final String targetAccount="22222222-2222-4222-8222-222222222222";
    @BeforeEach void setup() throws Exception {
        String url=System.getenv("TEST_DB_JDBC_URL");
        Assumptions.assumeTrue(url!=null&&url.startsWith("jdbc:postgresql://"),"Requires isolated CI PostgreSQL");
        String host=java.net.URI.create(url.substring(5)).getHost();
        assertTrue(java.util.Set.of("localhost","127.0.0.1","postgres").contains(host),"Refuse a shared database");
        String suffix=UUID.randomUUID().toString().replace("-","");ss="mig_s_"+suffix;ts="mig_t_"+suffix;
        source=DriverManager.getConnection(url,System.getenv("TEST_DB_USERNAME"),System.getenv("TEST_DB_PASSWORD"));
        target=DriverManager.getConnection(url,System.getenv("TEST_DB_USERNAME"),System.getenv("TEST_DB_PASSWORD"));
        for(var entry:java.util.Map.of(ss,source,ts,target).entrySet())try(var s=entry.getValue().createStatement()){
            String schema=entry.getKey();s.execute("CREATE SCHEMA "+schema);
            s.execute("CREATE TABLE "+schema+".accounts(id uuid primary key,email text unique not null,password_hash text not null,mfa_enabled boolean not null,totp_secret text)");
            s.execute("CREATE TABLE "+schema+".account_roles(account_id uuid references "+schema+".accounts,role_id text,primary key(account_id,role_id))");
            s.execute("CREATE TABLE "+schema+".clients(id uuid primary key,account_id uuid references "+schema+".accounts,first_name text)");
            s.execute("CREATE TABLE "+schema+".plans(id uuid primary key,name text unique,price_pen numeric(12,2))");
            s.execute("CREATE TABLE "+schema+".memberships(id uuid primary key,client_id uuid references "+schema+".clients,plan_id uuid references "+schema+".plans)");
            s.execute("CREATE TABLE "+schema+".payment_records(id uuid primary key,membership_id uuid references "+schema+".memberships,amount_pen numeric(12,2))");
            s.execute("CREATE TABLE "+schema+".sessions(token text primary key,account_id uuid references "+schema+".accounts)");
            s.execute("CREATE TABLE "+schema+".managed_images(id uuid primary key,account_id uuid references "+schema+".accounts,image_bytes bytea not null,thumbnail bytea)");
            s.execute("CREATE TABLE "+schema+".documents(id uuid primary key,client_id uuid references "+schema+".clients,country_code text,document_type text,document_number text,unique(country_code,document_type,document_number))");
            s.execute("CREATE TABLE "+schema+".audit_events(id bigint primary key,details text)");
        }
        try(var s=source.createStatement()){
            s.execute("INSERT INTO "+ss+".accounts VALUES ('"+sourceAccount+"','owner@example.test','bcrypt-original',true,'totp-original')");
            s.execute("INSERT INTO "+ss+".account_roles VALUES ('"+sourceAccount+"','SUPER_ADMIN')");
            s.execute("INSERT INTO "+ss+".clients VALUES ('33333333-3333-4333-8333-333333333333','"+sourceAccount+"','Synthetic')");
            s.execute("INSERT INTO "+ss+".plans VALUES ('44444444-4444-4444-8444-444444444444','Plan',129.90)");
            s.execute("INSERT INTO "+ss+".memberships VALUES ('55555555-5555-4555-8555-555555555555','33333333-3333-4333-8333-333333333333','44444444-4444-4444-8444-444444444444')");
            s.execute("INSERT INTO "+ss+".payment_records VALUES ('66666666-6666-4666-8666-666666666666','55555555-5555-4555-8555-555555555555',129.90)");
            s.execute("INSERT INTO "+ss+".sessions VALUES ('do-not-copy','"+sourceAccount+"')");
            s.execute("INSERT INTO "+ss+".audit_events VALUES (1,'Render history')");
        }
        try(var p=source.prepareStatement("INSERT INTO "+ss+".managed_images VALUES ('88888888-8888-4888-8888-888888888888',?::uuid,?,?)")){
            p.setString(1,sourceAccount);p.setBytes(2,new byte[1024*1024]);p.setBytes(3,new byte[]{1,2,3});p.executeUpdate();
        }
        try(var s=target.createStatement()){
            s.execute("INSERT INTO "+ts+".accounts VALUES ('"+targetAccount+"','owner@example.test','bootstrap',false,null)");
            s.execute("INSERT INTO "+ts+".plans VALUES ('77777777-7777-4777-8777-777777777777','Plan',100.00)");
            s.execute("INSERT INTO "+ts+".sessions VALUES ('old-azure-session','"+targetAccount+"')");
            s.execute("INSERT INTO "+ts+".audit_events VALUES (1,'Azure history')");
        }
        source.setReadOnly(true);source.setAutoCommit(false);source.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);target.setAutoCommit(false);
    }
    long count(Connection c,String schema,String table)throws Exception{
        try(var s=c.createStatement();var r=s.executeQuery("SELECT count(*) FROM "+schema+"."+table)){r.next();return r.getLong(1);}
    }
    @AfterEach void cleanup()throws Exception{
        if(source!=null){if(!source.getAutoCommit())source.rollback();source.close();source=null;}
        if(target!=null){if(target.getAutoCommit())target.setAutoCommit(false);else target.rollback();try(var s=target.createStatement()){
            s.execute("DROP SCHEMA "+ts+" CASCADE");s.execute("DROP SCHEMA "+ss+" CASCADE");
            if(backupName!=null)s.execute("DROP SCHEMA "+PilotDataMigration.q(backupName)+" CASCADE");
        }target.commit();target.close();}if(source!=null){source.rollback();source.close();}
    }
    @Test void copiesMoneyPasswordMfaAndRelationshipsWithoutSourceWritesAndIsIdempotent()throws Exception{
        var engine=new PilotDataMigration.Engine(source,target,ss,ts);var plan=engine.plan();
        assertEquals(2,plan.remappedIdentities());assertFalse(plan.sourceCounts().containsKey("sessions"));
        String backup=engine.apply(plan.fingerprint());backupName=backup;target.commit();
        assertTrue(backup.startsWith("gymvip_migration_backup_"));
        assertEquals(1,count(target,ts,"accounts"));assertEquals(1,count(target,ts,"clients"));assertEquals(0,count(target,ts,"sessions"));
        assertEquals(1,count(source,ss,"sessions"));assertEquals(1,count(source,ss,"accounts"));
        try(var s=target.createStatement();var r=s.executeQuery("SELECT password_hash,mfa_enabled,totp_secret FROM "+ts+".accounts")){
            r.next();assertEquals("bcrypt-original",r.getString(1));assertTrue(r.getBoolean(2));assertEquals("totp-original",r.getString(3));
        }
        try(var s=target.createStatement();var r=s.executeQuery("SELECT amount_pen FROM "+ts+".payment_records")){r.next();assertEquals(new java.math.BigDecimal("129.90"),r.getBigDecimal(1));}
        try(var s=target.createStatement();var r=s.executeQuery("SELECT octet_length(image_bytes),thumbnail FROM "+ts+".managed_images")){r.next();assertEquals(1024*1024,r.getInt(1));assertArrayEquals(new byte[]{1,2,3},r.getBytes(2));}
        try(var s=target.createStatement();var r=s.executeQuery("SELECT password_hash FROM "+backup+".accounts")){r.next();assertEquals("bootstrap",r.getString(1));}
        assertEquals(0,engine.plan().changedRows());assertEquals("NO_CHANGES",engine.apply(engine.plan().fingerprint()));
    }
    @Test void failureRollsBackBackupAndEveryPartialWrite()throws Exception{
        try(var s=target.createStatement()){s.execute("ALTER TABLE "+ts+".payment_records ADD CHECK(amount_pen<100)");}target.commit();
        var engine=new PilotDataMigration.Engine(source,target,ss,ts);var plan=engine.plan();
        assertThrows(SQLException.class,()->engine.apply(plan.fingerprint()));target.rollback();
        assertEquals(0,count(target,ts,"clients"));assertEquals(1,count(target,ts,"sessions"));
        try(var s=target.createStatement();var r=s.executeQuery("SELECT password_hash FROM "+ts+".accounts")){r.next();assertEquals("bootstrap",r.getString(1));}
    }
    @Test void changedDestinationRejectsPreviewBeforeAnyBackup()throws Exception{
        var engine=new PilotDataMigration.Engine(source,target,ss,ts);var plan=engine.plan();
        try(var s=target.createStatement()){s.execute("UPDATE "+ts+".plans SET price_pen=99");}
        var e=assertThrows(IllegalStateException.class,()->engine.apply(plan.fingerprint()));assertEquals("STALE_MIGRATION_PREVIEW",e.getMessage());
        assertEquals(0,count(target,ts,"clients"));
    }
    @Test void sourceConnectionRejectsWrites()throws Exception{
        var e=assertThrows(SQLException.class,()->{try(var s=source.createStatement()){s.execute("DELETE FROM "+ss+".accounts");}});
        assertEquals("25006",e.getSQLState());
    }
    @Test void preserveAzureAddsSourceDataWithoutChangingExistingRowsOrSessions()throws Exception{
        try(var s=target.createStatement()){
            s.execute("INSERT INTO "+ts+".clients VALUES ('99999999-9999-4999-8999-999999999999','"+targetAccount+"','Keep Azure')");
        }target.commit();
        var engine=new PilotDataMigration.Engine(source,target,ss,ts);var plan=engine.plan();
        backupName=engine.apply(plan.fingerprint(),true);target.commit();
        assertEquals(2,count(target,ts,"clients"));assertEquals(1,count(target,ts,"sessions"));
        assertEquals(1,count(source,ss,"clients"));assertEquals(1,count(target,ts,"payment_records"));
        try(var s=target.createStatement();var r=s.executeQuery("SELECT first_name FROM "+ts+".clients WHERE id='99999999-9999-4999-8999-999999999999'")){
            r.next();assertEquals("Keep Azure",r.getString(1));
        }
        try(var s=target.createStatement();var r=s.executeQuery("SELECT password_hash,mfa_enabled FROM "+ts+".accounts")){
            r.next();assertEquals("bootstrap",r.getString(1));assertFalse(r.getBoolean(2));
        }
        try(var s=target.createStatement();var r=s.executeQuery("SELECT details FROM "+ts+".audit_events WHERE id=1")){r.next();assertEquals("Azure history",r.getString(1));}
        try(var s=target.createStatement();var r=s.executeQuery("SELECT details FROM "+backupName+".render_audit_events WHERE id=1")){r.next();assertEquals("Render history",r.getString(1));}
        assertEquals(1,engine.legacyAuditArchived());
        assertEquals("NO_CHANGES",engine.apply(engine.plan().fingerprint(),true));
    }
    @Test void documentCollisionNeverReassignsAnExistingPerson()throws Exception{
        try(var s=source.createStatement()){
            // Restore write access only for the synthetic fixture, before starting its readonly snapshot.
            source.rollback();source.setAutoCommit(true);source.setReadOnly(false);
            s.execute("INSERT INTO "+ss+".documents VALUES ('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa','33333333-3333-4333-8333-333333333333','PE','DNI','00001234')");
            source.setReadOnly(true);source.setAutoCommit(false);
        }
        try(var s=target.createStatement()){
            s.execute("INSERT INTO "+ts+".clients VALUES ('99999999-9999-4999-8999-999999999999','"+targetAccount+"','Keep Azure')");
            s.execute("INSERT INTO "+ts+".documents VALUES ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb','99999999-9999-4999-8999-999999999999','PE','DNI','00001234')");
        }target.commit();
        var e=assertThrows(IllegalStateException.class,()->new PilotDataMigration.Engine(source,target,ss,ts).plan());
        assertEquals("DOCUMENT_OWNER_COLLISION",e.getMessage());assertEquals(1,count(target,ts,"clients"));
    }
    @Test void normalizedPlanNameReusesAzurePlanAndRemapsMembershipWithoutChangingPrice() throws Exception {
        source.rollback();source.setAutoCommit(true);source.setReadOnly(false);
        for(var entry:java.util.Map.of(ss,source,ts,target).entrySet())try(var s=entry.getValue().createStatement()){
            String schema=entry.getKey();
            s.execute("ALTER TABLE "+schema+".plans ADD COLUMN organization_id uuid DEFAULT 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'");
            s.execute("CREATE UNIQUE INDEX normalized_plan_"+schema+" ON "+schema+".plans(organization_id,lower(name))");
        }
        try(var s=source.createStatement()){s.execute("UPDATE "+ss+".plans SET name='PLAN'");}
        source.setReadOnly(true);source.setAutoCommit(false);target.commit();
        var engine=new PilotDataMigration.Engine(source,target,ss,ts);var plan=engine.plan();
        backupName=engine.apply(plan.fingerprint(),true);target.commit();
        assertEquals(1,count(target,ts,"plans"));
        try(var s=target.createStatement();var r=s.executeQuery("SELECT p.name,p.price_pen FROM "+ts+".memberships m JOIN "+ts+".plans p ON p.id=m.plan_id")){
            assertTrue(r.next());assertEquals("Plan",r.getString(1));assertEquals(new java.math.BigDecimal("100.00"),r.getBigDecimal(2));
        }
    }}
