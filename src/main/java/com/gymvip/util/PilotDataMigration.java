package com.gymvip.util;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;

/** One-shot operator tool. No bean, endpoint, scheduler, provider call or source write. */
public final class PilotDataMigration {
    public static final String API="https://gymvip-api-pilot.salmonwave-b60d55e2.westus.azurecontainerapps.io";
    private static final ObjectMapper JSON=new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private static final Set<String> EXCLUDED=Set.of("flyway_schema_history","sessions","password_reset_tokens","audit_events",
            "member_signup_challenges","account_email_changes","member_access_invitations",
            "company_activation_invitations","attendance_terminal_challenges","member_dynamic_qr_tokens",
            "member_device_tokens","notification_outbox","sent_reminder_dispatches","evaluated_reminder_cuts",
            "reminder_configurations","app_releases","attendance_terminals","data_import_batches",
            "data_import_company_staging","data_import_unit_batches");
    private PilotDataMigration() {}

    public static void validateEndpoints(String source,String destination) {
        URI s=URI.create(source.replaceFirst("^jdbc:","")),d=URI.create(destination.replaceFirst("^jdbc:",""));
        if(!source.startsWith("jdbc:postgresql://")||!destination.startsWith("jdbc:postgresql://")
                ||s.getHost()==null||!s.getHost().endsWith(".render.com")||s.getUserInfo()!=null
                ||!"pg-gymvip-pilot-061cddc.postgres.database.azure.com".equals(d.getHost())
                ||!"/gymvip_pilot_core".equals(d.getPath())||d.getUserInfo()!=null
                ||(d.getQuery()!=null&&d.getQuery().matches("(?i).*(user|password|host|dbname)=.*")))
            throw new IllegalArgumentException("UNAPPROVED_MIGRATION_ENDPOINT");
    }
    public static boolean includedTable(String table){return !EXCLUDED.contains(table);}
    public static Map<String,String> accountAliases(List<? extends Map<String,?>> source,List<? extends Map<String,?>> target){
        Map<String,String> result=new HashMap<>();
        for(var row:source)for(var existing:target){
            boolean email=Objects.toString(row.get("email"),"").equalsIgnoreCase(Objects.toString(existing.get("email"),""));
            if(Objects.equals(row.get("id"),existing.get("id"))&&!email)throw new IllegalStateException("ACCOUNT_IDENTITY_COLLISION");
            if(email&&!Objects.equals(row.get("id"),existing.get("id")))result.put(row.get("id").toString(),existing.get("id").toString());
        }
        return result;
    }
    static boolean samePlanName(Map<String,Object> a,Map<String,Object> b){
        return a.get("organization_id")!=null&&Objects.equals(a.get("organization_id"),b.get("organization_id"))
                &&a.get("name") instanceof String name&&b.get("name") instanceof String existing
                &&name.equalsIgnoreCase(existing);
    }
    public static Map<String,Object> transform(String table,Map<String,Object> original,Map<String,String> aliases,Set<String> accountFk){
        var row=new LinkedHashMap<>(original);
        if(table.equals("accounts")&&row.get("id")!=null)row.computeIfPresent("id",(k,v)->aliases.containsKey(v.toString())?aliases.get(v.toString()):v);
        for(String column:accountFk)row.computeIfPresent(column,(k,v)->aliases.containsKey(v.toString())?aliases.get(v.toString()):v);
        for(String column:List.of("avatar_url","image_url","media_url")){
            Object value=row.get(column);
            if(value instanceof String url&&url.matches("https://gymvip-backend\\.onrender\\.com/api/v1/(public/)?media/[^?#]+"))
                row.put(column,url.substring("https://gymvip-backend.onrender.com".length()));
        }
        return row;
    }
    public static List<String> orderTables(Map<String,Set<String>> dependencies){
        var left=new TreeSet<>(dependencies.keySet());var ordered=new ArrayList<String>();
        while(!left.isEmpty()){
            String next=left.stream().filter(t->dependencies.get(t).stream().noneMatch(p->!p.equals(t)&&left.contains(p))).findFirst()
                    .orElseThrow(()->new IllegalStateException("CYCLIC_TABLE_DEPENDENCY"));
            ordered.add(next);left.remove(next);
        }
        return ordered;
    }
    public static String reviewValue(String table,String field,Object value){
        if(value==null)return "—";
        if(field.matches(".*(password|secret|token|recovery|hash).*"))return "[PROTEGIDO]";
        String text=value.toString();
        if(field.contains("email")||field.contains("correo"))return text.isEmpty()?"":text.substring(0,1)+"***@***";
        if(field.contains("phone")||field.equals("document_number"))return text.length()>4?"****"+text.substring(text.length()-4):"[PROTEGIDO]";
        if(value instanceof Number||value instanceof Boolean)return text;
        if(field.equals("id")||field.endsWith("_id"))return "ref:"+text.substring(0,Math.min(8,text.length()));
        if(field.endsWith("_at")||field.endsWith("_date")||Set.of("code","name","title","status","role_id","publish_status","country_code","document_type","member_code").contains(field))return text.substring(0,Math.min(300,text.length()));
        if(table.equals("organization_commercial_profiles")&&Set.of("headline","tagline","about_text","slug").contains(field))return text.substring(0,Math.min(1500,text.length()));
        if(value instanceof Map<?,?> map&&map.containsKey("sha256"))return "[binario: "+map.get("length")+" bytes]";
        return "[texto: "+text.length()+" caracteres]";
    }
    static String q(String name){if(!name.matches("[a-z][a-z0-9_]*"))throw new IllegalArgumentException("UNSAFE_IDENTIFIER");return '"'+name+'"';}
    static String failureCode(Exception error) {
        if(error instanceof SQLException sql){
            String state=Objects.toString(sql.getSQLState(),"UNKNOWN");
            // PostgreSQL detail contains row values; release only a validated constraint identifier.
            try {
                Object detail=sql.getClass().getMethod("getServerErrorMessage").invoke(sql);
                Object name=detail.getClass().getMethod("getConstraint").invoke(detail);
                if(name instanceof String constraint&&constraint.matches("[a-z][a-z0-9_]{0,62}"))
                    return state+"_"+constraint.toUpperCase(Locale.ROOT);
            } catch(ReflectiveOperationException|NullPointerException ignored) { }
            return state;
        }
        return error instanceof IllegalStateException||error instanceof IllegalArgumentException
                ?Objects.toString(error.getMessage(),"OPERATION_REJECTED"):error.getClass().getSimpleName();
    }
    public record Fk(String column,String parent,String parentColumn){}
    public record Table(String name,List<String> columns,List<String> pk,List<List<String>> unique,List<Fk> fks){}
    public record Plan(String fingerprint,long changedRows,int remappedIdentities,Map<String,Integer> sourceCounts,
                       Map<String,Table> tables,Map<String,List<Map<String,Object>>> rows,
                       Map<String,List<Map<String,Object>>> sourceRows,Map<String,Integer> targetCounts,
                       List<Map<String,String>> differences){}

    public static final class Engine {
        private final Connection source,target;
        private final String ss,ts;
        private int legacyAuditArchived;
        private final Map<String,Integer> insertedCounts=new TreeMap<>();
        public int legacyAuditArchived(){return legacyAuditArchived;}
        public Map<String,Integer> insertedCounts(){return Map.copyOf(insertedCounts);}
        public Engine(Connection source,Connection target,String sourceSchema,String targetSchema){
            this.source=source;this.target=target;this.ss=sourceSchema;this.ts=targetSchema;q(ss);q(ts);
        }
        private List<String> names(Connection c,String schema)throws SQLException{
            var result=new ArrayList<String>();
            try(var p=c.prepareStatement("SELECT tablename FROM pg_tables WHERE schemaname=? ORDER BY tablename")){
                p.setString(1,schema);try(var r=p.executeQuery()){while(r.next())result.add(r.getString(1));}
            }return result;
        }
        private Table metadata(String name)throws SQLException{
            var md=target.getMetaData();var columns=new ArrayList<String>();var pk=new TreeMap<Integer,String>();
            try(var r=md.getColumns(null,ts,name,null)){while(r.next())if(!"YES".equals(r.getString("IS_GENERATEDCOLUMN")))columns.add(r.getString("COLUMN_NAME"));}
            try(var r=md.getPrimaryKeys(null,ts,name)){while(r.next())pk.put(r.getInt("KEY_SEQ"),r.getString("COLUMN_NAME"));}
            var indexes=new TreeMap<String,TreeMap<Integer,String>>();
            try(var r=md.getIndexInfo(null,ts,name,true,false)){while(r.next()){
                String idx=r.getString("INDEX_NAME"),column=r.getString("COLUMN_NAME");
                if(idx!=null&&column!=null)indexes.computeIfAbsent(idx,k->new TreeMap<>()).put(r.getInt("ORDINAL_POSITION"),column);
            }}
            var fks=new ArrayList<Fk>();try(var r=md.getImportedKeys(null,ts,name)){while(r.next()){
                if(!ts.equals(r.getString("PKTABLE_SCHEM")))throw new IllegalStateException("CROSS_SCHEMA_FOREIGN_KEY");
                fks.add(new Fk(r.getString("FKCOLUMN_NAME"),r.getString("PKTABLE_NAME"),r.getString("PKCOLUMN_NAME")));
            }}
            return new Table(name,columns,List.copyOf(pk.values()),indexes.values().stream().map(v->List.copyOf(v.values())).toList(),fks);
        }
        private List<Map<String,Object>> read(Connection c,String schema,String table)throws Exception{
            var out=new ArrayList<Map<String,Object>>();long bytes=0;
            var projection=new ArrayList<String>();
            try(var columns=c.getMetaData().getColumns(null,schema,table,null)){while(columns.next()){
                String col=columns.getString("COLUMN_NAME");
                if(binaryType(columns.getInt("DATA_TYPE")))projection.add("CASE WHEN "+q(col)+" IS NULL THEN NULL ELSE json_build_object('sha256',encode(sha256("+q(col)+"),'hex'),'length',octet_length("+q(col)+")) END AS "+q(col));
                else projection.add(q(col));
            }}
            try(var s=c.createStatement()){s.setQueryTimeout(20);try(var r=s.executeQuery("SELECT row_to_json(t)::text FROM (SELECT "+String.join(",",projection)+" FROM "+q(schema)+"."+q(table)+") t")){
                while(r.next()){
                    String json=r.getString(1);bytes+=json.length();
                    if(out.size()>=5000||bytes>32L*1024*1024)throw new IllegalStateException("PILOT_DATA_LIMIT");
                    out.add(JSON.readValue(json,new TypeReference<LinkedHashMap<String,Object>>(){}));
                }
            }}return out;
        }
        private static boolean binaryType(int type){return type==Types.BINARY||type==Types.VARBINARY||type==Types.LONGVARBINARY;}
        private Set<String> binaryColumns(String table)throws SQLException{
            var result=new HashSet<String>();try(var r=source.getMetaData().getColumns(null,ss,table,null)){
                while(r.next())if(binaryType(r.getInt("DATA_TYPE")))result.add(r.getString("COLUMN_NAME"));
            }return result;
        }
        private static boolean sameKey(Map<String,Object> a,Map<String,Object> b,List<String> keys,boolean email){
            return !keys.isEmpty()&&keys.stream().allMatch(k->a.get(k)!=null&&b.get(k)!=null&&
                    (email&&k.equals("email")?a.get(k).toString().equalsIgnoreCase(b.get(k).toString()):Objects.equals(a.get(k),b.get(k))));
        }
        public Plan plan()throws Exception{
            var targetNames=new HashSet<>(names(target,ts));var tables=new TreeMap<String,Table>();
            var inputs=new TreeMap<String,List<Map<String,Object>>>();var current=new TreeMap<String,List<Map<String,Object>>>();
            for(String name:names(source,ss))if(includedTable(name)){
                var rows=read(source,ss,name);if(rows.isEmpty())continue;
                if(!targetNames.contains(name))throw new IllegalStateException("TARGET_TABLE_MISSING");
                Table t=metadata(name);if(t.columns.isEmpty())throw new IllegalStateException("TARGET_COLUMNS_MISSING");
                if(rows.getFirst().keySet().stream().anyMatch(k->!t.columns.contains(k)))throw new IllegalStateException("TARGET_COLUMN_MISSING");
                tables.put(name,t);inputs.put(name,rows);current.put(name,read(target,ts,name));
            }
            var deps=new TreeMap<String,Set<String>>();for(var t:tables.values()){
                var parents=new HashSet<String>();for(var f:t.fks)parents.add(f.parent);deps.put(t.name,parents);
            }
            var aliases=new HashMap<String,Map<String,String>>();aliases.put("accounts",accountAliases(inputs.getOrDefault("accounts",List.of()),current.getOrDefault("accounts",List.of())));
            var transformed=new LinkedHashMap<String,List<Map<String,Object>>>();var differences=new ArrayList<Map<String,String>>();long changes=0;int mapped=0;
            for(String name:orderTables(deps)){
                Table t=tables.get(name);var rows=new ArrayList<Map<String,Object>>();
                Map<String,String> own=aliases.computeIfAbsent(name,k->new HashMap<>());
                var assigned=new HashSet<Object>();
                for(var original:inputs.get(name)){
                    var row=new LinkedHashMap<>(transform(name,original,aliases.get("accounts"),Set.of()));
                    for(var f:t.fks)if(f.parentColumn.equals("id")&&row.get(f.column)!=null){
                        var mapping=aliases.getOrDefault(f.parent,Map.of());String v=row.get(f.column).toString();if(mapping.containsKey(v))row.put(f.column,mapping.get(v));
                    }
                    if(t.pk.equals(List.of("id"))){
                        Object originalId=original.get("id");Object resolved=own.containsKey(originalId.toString())?own.get(originalId.toString()):originalId;
                        // V47 uses an expression index; JDBC getIndexInfo cannot expose lower(name) as a column.
                        if(name.equals("plans"))for(var existing:current.get(name))if(samePlanName(row,existing)){
                            Object candidate=existing.get("id");
                            if(!resolved.equals(originalId)&&!resolved.equals(candidate))throw new IllegalStateException("AMBIGUOUS_IDENTITY");
                            resolved=candidate;
                        }
                        for(var existing:current.get(name))for(var keys:t.unique)if(!keys.equals(t.pk)&&sameKey(row,existing,keys,name.equals("accounts"))){
                            if(name.equals("documents")&&!Objects.equals(row.get("client_id"),existing.get("client_id")))throw new IllegalStateException("DOCUMENT_OWNER_COLLISION");
                            Object candidate=existing.get("id");
                            if(!resolved.equals(originalId)&&!resolved.equals(candidate))throw new IllegalStateException("AMBIGUOUS_IDENTITY");resolved=candidate;
                        }
                        if(!assigned.add(resolved))throw new IllegalStateException("DUPLICATE_RESOLVED_IDENTITY");
                        if(!resolved.equals(originalId))own.put(originalId.toString(),resolved.toString());row.put("id",resolved);
                    }
                    List<String> key=t.pk.isEmpty()?new ArrayList<>(row.keySet()):t.pk;
                    var existing=current.get(name).stream().filter(x->sameKey(row,x,key,false)).findFirst();
                    if(name.equals("documents")&&existing.isPresent()&&!Objects.equals(row.get("client_id"),existing.get().get("client_id")))throw new IllegalStateException("DOCUMENT_OWNER_COLLISION");
                    if(existing.isEmpty()||row.entrySet().stream().anyMatch(e->!Objects.equals(e.getValue(),existing.get().get(e.getKey()))))changes++;
                    if(existing.isPresent())for(var cell:row.entrySet())if(!Objects.equals(cell.getValue(),existing.get().get(cell.getKey()))){
                        String record=key.stream().map(k->reviewValue(name,k,row.get(k))).reduce((a,b)->a+" / "+b).orElse("");
                        differences.add(Map.of("table",name,"record",record,"field",cell.getKey(),"source",reviewValue(name,cell.getKey(),cell.getValue()),"target",reviewValue(name,cell.getKey(),existing.get().get(cell.getKey()))));
                    }
                    rows.add(row);
                }
                mapped+=own.size();transformed.put(name,rows);
            }
            var digest=MessageDigest.getInstance("SHA-256");
            for(var snapshot:List.of(inputs,current))for(var e:snapshot.entrySet()){
                digest.update(e.getKey().getBytes(StandardCharsets.UTF_8));var encoded=new ArrayList<String>();for(var row:e.getValue())encoded.add(JSON.writeValueAsString(row));
                Collections.sort(encoded);for(String row:encoded)digest.update(row.getBytes(StandardCharsets.UTF_8));
            }
            var counts=new TreeMap<String,Integer>();inputs.forEach((k,v)->counts.put(k,v.size()));
            var targetCounts=new TreeMap<String,Integer>();current.forEach((k,v)->targetCounts.put(k,v.size()));
            return new Plan(HexFormat.of().formatHex(digest.digest()),changes,mapped,counts,tables,transformed,inputs,targetCounts,differences);
        }
        public String apply(String expected)throws Exception{
            return apply(expected,false);
        }
        public String apply(String expected,boolean preserveAzure)throws Exception{
            if(target.getAutoCommit())throw new IllegalStateException("TARGET_TRANSACTION_REQUIRED");
            // Lock before re-reading the snapshot. Never apply a stale preview.
            try(var s=target.createStatement()){
                s.execute("SET LOCAL lock_timeout='5s'");s.execute("SET LOCAL statement_timeout='30s'");
                s.execute("SELECT pg_advisory_xact_lock(473841,20261201)");
                var tables=names(target,ts).stream().filter(PilotDataMigration::includedTable).toList();
                if(!tables.isEmpty())s.execute("LOCK TABLE "+String.join(",",tables.stream().map(t->q(ts)+"."+q(t)).toList())+" IN SHARE ROW EXCLUSIVE MODE");
            }
            Plan plan=plan();if(!plan.fingerprint.equals(expected))throw new IllegalStateException("STALE_MIGRATION_PREVIEW");
            if(plan.changedRows==0)return "NO_CHANGES";
            if(preserveAzure){
                boolean additions=false;
                var existingAccounts=plan.tables.containsKey("accounts")?read(target,ts,"accounts"):List.<Map<String,Object>>of();
                for(var item:plan.rows.entrySet()){
                    Table t=plan.tables.get(item.getKey());var current=read(target,ts,t.name);
                    for(var row:item.getValue()){
                        if(current.stream().anyMatch(r->sameKey(row,r,t.pk,false)))continue;
                        if(Set.of("account_roles","account_branch_assignments","staff_profiles").contains(t.name)
                                &&existingAccounts.stream().anyMatch(r->Objects.equals(r.get("id"),row.get("account_id"))))continue;
                        additions=true;
                    }
                }
                if(!additions)return "NO_CHANGES";
            }
            // This command is a one-time cutover from seed-only Azure, not an unrestricted overwrite tool.
            for(String table:List.of("clients","memberships","payment_records"))if(!preserveAzure&&names(target,ts).contains(table)){
                try(var s=target.createStatement();var r=s.executeQuery("SELECT count(*) FROM "+q(ts)+"."+q(table))){r.next();if(r.getLong(1)!=0)throw new IllegalStateException("DESTINATION_HAS_BUSINESS_DATA_"+table.toUpperCase(Locale.ROOT));}
            }
            String backup="gymvip_migration_backup_"+UUID.randomUUID().toString().replace("-","");
            try(var s=target.createStatement()){
                s.execute("CREATE SCHEMA "+q(backup));s.execute("REVOKE ALL ON SCHEMA "+q(backup)+" FROM PUBLIC");
                for(String name:names(target,ts)){
                    s.execute("CREATE TABLE "+q(backup)+"."+q(name)+" AS TABLE "+q(ts)+"."+q(name));
                    s.execute("REVOKE ALL ON TABLE "+q(backup)+"."+q(name)+" FROM PUBLIC");
                }
            }
            var baseline=new LinkedHashMap<String,List<Map<String,Object>>>();
            for(String table:plan.tables.keySet())baseline.put(table,read(target,ts,table));
            var verification=new LinkedHashMap<String,List<Map<String,Object>>>();
            for(var e:plan.rows.entrySet()){
                Table t=plan.tables.get(e.getKey());
                var expectedRows=new ArrayList<Map<String,Object>>();verification.put(t.name,expectedRows);
                Set<String> binary=binaryColumns(t.name);int rowIndex=0;
                for(var row:e.getValue()){
                    var original=plan.sourceRows.get(t.name).get(rowIndex++);
                    var existing=baseline.get(t.name).stream().filter(r->sameKey(row,r,t.pk,false)).findFirst();
                    if(preserveAzure&&existing.isPresent()){expectedRows.add(existing.get());continue;}
                    if(preserveAzure&&Set.of("account_roles","account_branch_assignments","staff_profiles").contains(t.name)
                            &&baseline.getOrDefault("accounts",List.of()).stream().anyMatch(r->Objects.equals(r.get("id"),row.get("account_id"))))continue;
                    expectedRows.add(row);
                    var cols=new ArrayList<>(row.keySet());String columns=String.join(",",cols.stream().map(PilotDataMigration::q).toList());
                    String projection=String.join(",",cols.stream().map(k->binary.contains(k)?"?":q(k)).toList());
                    String sql="INSERT INTO "+q(ts)+"."+q(t.name)+" ("+columns+") SELECT "+projection+" FROM json_populate_record(NULL::"+q(ts)+"."+q(t.name)+",CAST(? AS json))";
                    if(t.pk.isEmpty())throw new IllegalStateException("PRIMARY_KEY_REQUIRED");
                    var updates=cols.stream().filter(k->!t.pk.contains(k)).map(k->q(k)+"=EXCLUDED."+q(k)).toList();
                    sql+=" ON CONFLICT ("+String.join(",",t.pk.stream().map(PilotDataMigration::q).toList())+") "+(preserveAzure||updates.isEmpty()?"DO NOTHING":"DO UPDATE SET "+String.join(",",updates));
                    var payload=new LinkedHashMap<>(row);binary.forEach(payload::remove);
                    try(var p=target.prepareStatement(sql)){
                        if(binary.isEmpty()){p.setString(1,JSON.writeValueAsString(payload));p.executeUpdate();}
                        else{
                            String where=String.join(" AND ",t.pk.stream().map(k->q(k)+"::text=?").toList());
                            try(var blobs=source.prepareStatement("SELECT "+String.join(",",binary.stream().map(PilotDataMigration::q).toList())+" FROM "+q(ss)+"."+q(t.name)+" WHERE "+where)){
                                int key=1;for(String pk:t.pk)blobs.setString(key++,original.get(pk).toString());
                                try(var r=blobs.executeQuery()){
                                    if(!r.next())throw new IllegalStateException("SOURCE_BINARY_ROW_MISSING");
                                    int parameter=1;
                                    for(String column:cols)if(binary.contains(column)){
                                        Object info=row.get(column);
                                        if(info==null)p.setNull(parameter++,Types.BINARY);
                                        else{
                                            long length=((Number)((Map<?,?>)info).get("length")).longValue();
                                            if(length>8L*1024*1024)throw new IllegalStateException("BINARY_ROW_LIMIT");
                                            p.setBinaryStream(parameter++,r.getBinaryStream(column),length);
                                        }
                                    }
                                    p.setString(parameter,JSON.writeValueAsString(payload));p.executeUpdate();
                                }
                            }
                        }
                    }
                    insertedCounts.merge(t.name,1,Integer::sum);
                }
            }
            // Verify every transferred value before commit, including password/MFA hashes, exact money and FK values.
            for(var e:verification.entrySet()){
                Table t=plan.tables.get(e.getKey());var actual=read(target,ts,e.getKey());
                for(var expectedRow:e.getValue()){
                    var found=actual.stream().filter(r->sameKey(expectedRow,r,t.pk,false)).findFirst().orElseThrow(()->new IllegalStateException("MISSING_MIGRATED_ROW"));
                    if(expectedRow.entrySet().stream().anyMatch(x->!Objects.equals(x.getValue(),found.get(x.getKey()))))throw new IllegalStateException("MIGRATED_VALUE_MISMATCH");
                }
                if(preserveAzure)for(var before:baseline.get(e.getKey())){
                    var after=actual.stream().filter(r->sameKey(before,r,t.pk,false)).findFirst().orElseThrow(()->new IllegalStateException("AZURE_ROW_REMOVED"));
                    if(!before.equals(after))throw new IllegalStateException("AZURE_ROW_CHANGED");
                }
            }
            // Audit IDs are independent BIGSERIAL sequences in each environment.
            // Preserve Azure's live audit and archive Render's history in its own ID namespace.
            if(names(source,ss).contains("audit_events")&&names(target,ts).contains("audit_events")){
                try(var s=target.createStatement()){s.execute("CREATE TABLE "+q(backup)+".render_audit_events AS SELECT * FROM "+q(ts)+".audit_events WHERE false");}
                var legacy=read(source,ss,"audit_events");
                for(var row:legacy){
                    String columns=String.join(",",row.keySet().stream().map(PilotDataMigration::q).toList());
                    try(var p=target.prepareStatement("INSERT INTO "+q(backup)+".render_audit_events ("+columns+") SELECT "+columns+" FROM json_populate_record(NULL::"+q(ts)+".audit_events,CAST(? AS json))")){
                        p.setString(1,JSON.writeValueAsString(row));p.executeUpdate();
                    }
                }
                var copied=read(target,backup,"render_audit_events");
                var before=new ArrayList<String>();var after=new ArrayList<String>();
                for(var row:legacy)before.add(JSON.writeValueAsString(row));for(var row:copied)after.add(JSON.writeValueAsString(row));
                Collections.sort(before);Collections.sort(after);if(!before.equals(after))throw new IllegalStateException("LEGACY_AUDIT_MISMATCH");
                legacyAuditArchived=legacy.size();
                try(var s=target.createStatement()){s.execute("REVOKE ALL ON TABLE "+q(backup)+".render_audit_events FROM PUBLIC");}
            }
            try(var p=target.prepareStatement("CREATE TABLE "+q(backup)+".migration_receipt AS SELECT CURRENT_TIMESTAMP AS committed_at,CAST(? AS text) AS preview_fingerprint,CAST(? AS text) AS policy")){
                p.setString(1,expected);p.setString(2,preserveAzure?"KEEP_AZURE":"SEED_ONLY_CUTOVER");p.execute();
            }
            if(!preserveAzure&&names(target,ts).contains("sessions"))try(var s=target.createStatement()){s.executeUpdate("DELETE FROM "+q(ts)+".sessions");}
            return backup;
        }
    }

    public static void main(String[] args){
        try{
            if(args.length==0||!Set.of("inspect","apply").contains(args[0]))throw new IllegalArgumentException("MODE_REQUIRED");
            System.out.println("MIGRATION_INPUT_READY");System.out.flush();
            String line=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8)).readLine();
            if(line==null||line.length()>8192)throw new IllegalArgumentException("INVALID_PRIVATE_INPUT");
            var input=JSON.readTree(new String(Base64.getDecoder().decode(line),StandardCharsets.UTF_8));
            String sourceUrl=input.path("url").asText(),targetUrl=System.getenv("DB_JDBC_URL");validateEndpoints(sourceUrl,targetUrl);
            Properties sp=new Properties(),tp=new Properties();
            for(Properties p:List.of(sp,tp)){p.setProperty("sslmode","verify-full");p.setProperty("sslfactory","org.postgresql.ssl.DefaultJavaSSLFactory");p.setProperty("connectTimeout","12");p.setProperty("socketTimeout","45");}
            sp.setProperty("user",input.path("user").asText());sp.setProperty("password",input.path("password").asText());
            tp.setProperty("user",System.getenv("DB_USERNAME"));tp.setProperty("password",System.getenv("DB_PASSWORD"));
            // URL parameters override JDBC Properties; discard them so sslmode=require cannot weaken verify-full.
            sourceUrl=sourceUrl.split("\\?",2)[0];targetUrl=targetUrl.split("\\?",2)[0];
            try(var source=DriverManager.getConnection(sourceUrl,sp);var target=DriverManager.getConnection(targetUrl,tp)){
                source.setReadOnly(true);source.setAutoCommit(false);source.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
                target.setAutoCommit(false);
                try{
                    var engine=new Engine(source,target,"public","public");Plan plan=engine.plan();
                    if(args[0].equals("inspect")){
                        System.out.println("MIGRATION_REPORT "+JSON.writeValueAsString(Map.of("state","PREVIEW","fingerprint",plan.fingerprint,"changedRows",plan.changedRows,"remappedIdentities",plan.remappedIdentities,"sourceCounts",plan.sourceCounts,"targetCounts",plan.targetCounts,"differences",plan.differences)));
                        target.rollback();
                    }else{
                        if((args.length!=2&&args.length!=3)||!args[1].matches("[a-f0-9]{64}")||args.length==3&&!args[2].equals("KEEP_AZURE"))throw new IllegalArgumentException("PREVIEW_REQUIRED");
                        boolean preserve=args.length==3;
                        String backup=engine.apply(args[1],preserve);target.commit();
                        System.out.println("MIGRATION_REPORT "+JSON.writeValueAsString(Map.of("state","COMMITTED","backupSchema",backup,"sourceCounts",plan.sourceCounts,"remappedIdentities",plan.remappedIdentities,"valuesVerified",true,"sourceReadOnly",source.isReadOnly(),"azurePreserved",preserve,"legacyAuditArchived",engine.legacyAuditArchived(),"insertedCounts",engine.insertedCounts())));
                    }
                }catch(Exception e){target.rollback();throw e;}finally{source.rollback();}
            }
            System.out.println("MIGRATION_DONE");
        }catch(Exception e){
            String state=failureCode(e);
            // Never print exception details, database rows, hashes, credentials or stack traces.
            if(!state.matches("[A-Z_0-9]{3,80}"))state="MIGRATION_FAILED";
            System.out.println("MIGRATION_FAILED "+state);System.exit(2);
        }
    }
}
