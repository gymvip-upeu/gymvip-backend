package com.gymvip.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.service.LoyaltyBenefitAccess.Scope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.*;

@Service
@Transactional(isolation=Isolation.READ_COMMITTED)
public class LoyaltyBenefitService {
    private final OperationalSchedule calendar;
    private static final Set<String> CATEGORIES=Set.of("TRAINING","WELLBEING","EXPERIENCE");
    private static final List<String> TIERS=List.of("BRONCE","ORO","BLACK_VIP");
    private final JdbcTemplate jdbc;private final LoyaltyBenefitAccess access;private final AuditService audit;private final ObjectMapper mapper;private final Clock clock;private final LoyaltyBenefitAgendaService agenda;private final LoyaltyBenefitNoticeService notices;
    public LoyaltyBenefitService(JdbcTemplate jdbc,LoyaltyBenefitAccess access,AuditService audit,ObjectMapper mapper,Clock clock,LoyaltyBenefitAgendaService agenda,LoyaltyBenefitNoticeService notices){this.jdbc=jdbc;this.access=access;this.audit=audit;this.mapper=mapper;this.clock=clock;this.agenda=agenda;this.notices=notices;this.calendar=new OperationalSchedule(jdbc);}
    public record Benefit(UUID id,String code,String title,String terms,String category,int pointsCost,int capacity,int remaining,String minimumTier,String expiresOn,String status,int revision,boolean canRequest,String eligibility) {}
    public record Preference(List<String> categories,String sortOrder,boolean onlyAffordable,int revision) {}
    public record Request(UUID id,String code,UUID benefitId,String title,String terms,String expiresOn,int pointsCost,String status,int revision,String branchName,String memberName,boolean canCancel,boolean canFulfil,LoyaltyBenefitAgendaService.Appointment appointment) {}
    public record Page(List<Benefit> items,int page,boolean hasNext,boolean canConfigure,boolean canManage,String today) {}
    public record Queue(List<Request> items,int page,boolean hasNext,boolean canManage) {}
    public record Own(UUID accountId,UUID clientId,UUID organizationId,UUID branchId,String branchName,String generatedAt,String today,boolean enrolled,int pointsBalance,int balanceRevision,Preference preferences,List<Benefit> items,int page,boolean hasNext,List<Request> requests,int requestPage,boolean hasMoreRequests) {}
    public record Event(int revision,String action,String reason,String snapshot,String recordedAt) {}
    public record Detail(Benefit benefit,List<Event> history,boolean hasMore,boolean canConfigure) {}
    public record Result(UUID requestId,UUID entityId,int revision,Integer balanceRevision) {}
    public record CatalogCommand(UUID requestId,int expectedRevision,String action,String title,String terms,String category,Integer pointsCost,Integer capacity,String minimumTier,LocalDate expiresOn,String reason,boolean confirmed) {}
    public record OwnCommand(UUID requestId,String action,UUID entityId,int expectedRevision,Integer expectedBalanceRevision,List<String> categories,String sortOrder,Boolean onlyAffordable,UUID expectedClientId,UUID expectedOrganizationId,UUID expectedBranchId,boolean confirmed) {}
    public record StaffCommand(UUID requestId,String action,int expectedRevision,String reason,boolean confirmed) {}
    private record Balance(boolean enrolled,int points,int lifetime,int revision,String tier) {}
    private static final String BENEFITS="SELECT b.*,(SELECT COUNT(*) FROM loyalty_benefit_requests r WHERE r.benefit_id=b.id AND r.status<>'CANCELLED') AS occupied FROM loyalty_benefits b WHERE b.organization_id=? AND b.branch_id=?";
    private static final String REQUESTS="""
        SELECT r.*,b.title,b.terms,s.name AS branch_name,CASE WHEN c.branch_id=r.branch_id THEN COALESCE(NULLIF(trim(COALESCE(c.first_name,'')||' '||COALESCE(c.last_name,'')),''),'Miembro de la sede') ELSE 'Miembro fuera de esta sede' END AS member_name,
          (c.branch_id=r.branch_id) AS same_branch,c.status AS member_status,b.expires_on,a.id AS appointment_id,a.starts_at_utc,a.ends_at_utc,a.responsible_name,a.status AS appointment_status,a.revision AS appointment_revision
        FROM loyalty_benefit_requests r JOIN loyalty_benefits b ON b.id=r.benefit_id JOIN branches s ON s.id=r.branch_id JOIN clients c ON c.id=r.client_id LEFT JOIN loyalty_benefit_appointments a ON a.request_id=r.id
        WHERE r.organization_id=?
        """;
    private Balance balance(UUID client,boolean lock){
        var rows=jdbc.queryForList("SELECT * FROM loyalty_balances WHERE client_id=?"+(lock?" FOR UPDATE":""),client);
        if(rows.isEmpty())return new Balance(false,0,0,0,"BRONCE");
        var row=rows.getFirst();long points=((Number)row.get("points_balance")).longValue(),life=((Number)row.get("lifetime_points")).longValue();
        if(points<0||life<points||life>Integer.MAX_VALUE||!TIERS.contains(Objects.toString(row.get("tier_level"),"")))throw new ConflictException("El saldo histórico requiere revisión; no se modificaron puntos.");
        return new Balance(Boolean.TRUE.equals(row.get("enrolled")),(int)points,(int)life,((Number)row.get("revision")).intValue(),(String)row.get("tier_level"));
    }
    private Benefit benefit(Map<String,Object> row,Balance balance){
        UUID id=(UUID)row.get("id");int cost=((Number)row.get("points_cost")).intValue(),capacity=((Number)row.get("capacity")).intValue(),remaining=capacity-((Number)row.get("occupied")).intValue();
        if(remaining<0)throw new ConflictException("El cupo histórico del beneficio requiere revisión.");
        String status=(String)row.get("status"),minimum=(String)row.get("minimum_tier"),eligibility="STAFF_VIEW";
        if(balance!=null){var progress=LoyaltyProgress.calculate(balance.lifetime(),balance.tier());eligibility=!status.equals("ACTIVE")||LocalDate.parse(row.get("expires_on").toString()).isBefore(today())?"UNAVAILABLE":Boolean.TRUE.equals(row.get("already_requested"))?"ALREADY_REQUESTED":!balance.enrolled()?"NOT_ENROLLED":!progress.registeredTierMatches()?"TIER_REVIEW":TIERS.indexOf(progress.derivedTier())<TIERS.indexOf(minimum)?"LEVEL_REQUIRED":remaining==0?"NO_CAPACITY":balance.points()<cost?"LOW_POINTS":"READY";}
        return new Benefit(id,"BEN-"+shortId(id),(String)row.get("title"),(String)row.get("terms"),(String)row.get("category"),cost,capacity,remaining,minimum,row.get("expires_on").toString(),status,((Number)row.get("revision")).intValue(),eligibility.equals("READY"),eligibility);
    }
    private Benefit load(Scope scope,UUID id,boolean lock,Balance balance){
        var rows=jdbc.queryForList(BENEFITS+" AND b.id=?"+(lock?" FOR UPDATE OF b":""),scope.organization(),scope.branch(),id);
        return rows.stream().findFirst().map(row->benefit(row,balance)).orElseThrow(()->new ResourceNotFoundException("Beneficio no disponible en esta sede."));
    }
    private Preference preference(Scope s){return jdbc.query("SELECT * FROM loyalty_benefit_preferences WHERE client_id=? AND organization_id=? AND branch_id=?",(r,n)->new Preference(List.of(r.getString("categories").split(",")),r.getString("sort_order"),r.getBoolean("only_affordable"),r.getInt("revision")),s.client(),s.organization(),s.branch()).stream().findFirst().orElse(new Preference(List.of("EXPERIENCE","TRAINING","WELLBEING"),"NEWEST",false,0));}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ) public Own own(Authentication auth,int page,int requestPage){
        checkPage(page);checkPage(requestPage);var s=access.own(auth);var bal=balance(s.client(),false);var prefs=preference(s);
        if(prefs.categories().isEmpty()||prefs.categories().size()>3||!CATEGORIES.containsAll(prefs.categories())||new HashSet<>(prefs.categories()).size()!=prefs.categories().size())throw new ConflictException("Las preferencias guardadas requieren revisión.");
        var args=new ArrayList<Object>(List.of(s.client(),s.organization(),s.branch(),today()));String query=BENEFITS.replace("SELECT b.*,","SELECT b.*,EXISTS(SELECT 1 FROM loyalty_benefit_requests own WHERE own.benefit_id=b.id AND own.client_id=? AND own.status<>'CANCELLED') AS already_requested,")+" AND b.status='ACTIVE' AND b.expires_on>=? AND b.category IN ("+String.join(",",Collections.nCopies(prefs.categories().size(),"?"))+")";args.addAll(prefs.categories());
        if(prefs.onlyAffordable()){query+=" AND b.points_cost<=? AND ? AND b.minimum_tier IN ("+String.join(",",Collections.nCopies(TIERS.indexOf(bal.tier())+1,"?"))+") AND (SELECT COUNT(*) FROM loyalty_benefit_requests r WHERE r.benefit_id=b.id AND r.status<>'CANCELLED')<b.capacity";args.add(bal.points());args.add(bal.enrolled()&&LoyaltyProgress.calculate(bal.lifetime(),bal.tier()).registeredTierMatches());args.addAll(TIERS.subList(0,TIERS.indexOf(bal.tier())+1));}
        if(prefs.onlyAffordable()){query+=" AND NOT EXISTS(SELECT 1 FROM loyalty_benefit_requests own WHERE own.benefit_id=b.id AND own.client_id=? AND own.status<>'CANCELLED')";args.add(s.client());}
        query+=prefs.sortOrder().equals("COST_ASC")?" ORDER BY b.points_cost,b.created_at_utc DESC,b.id":" ORDER BY b.created_at_utc DESC,b.id";query+=" LIMIT 21 OFFSET ?";args.add(page*20);
        var items=jdbc.queryForList(query,args.toArray()).stream().map(row->benefit(row,bal)).toList();var requests=requests(s,null,requestPage,true);
        String name=jdbc.queryForObject("SELECT name FROM branches WHERE id=?",String.class,s.branch());
        return new Own(s.actor().getId(),s.client(),s.organization(),s.branch(),name,clock.instant().toString(),today().toString(),bal.enrolled(),bal.points(),bal.revision(),prefs,items.stream().limit(20).toList(),page,items.size()>20,requests.items(),requestPage,requests.hasNext());
    }
    @Transactional(readOnly=true) public Page list(Authentication auth,UUID org,UUID branch,int page){checkPage(page);var s=access.staff(auth,org,branch);var rows=jdbc.queryForList(BENEFITS+" ORDER BY b.created_at_utc DESC,b.id LIMIT 26 OFFSET ?",s.organization(),s.branch(),page*25);return new Page(rows.stream().limit(25).map(r->benefit(r,null)).toList(),page,rows.size()>25,s.configure(),s.manage(),today().toString());}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ) public Detail detail(Authentication auth,UUID org,UUID branch,UUID id){var s=access.staff(auth,org,branch);var row=load(s,id,false,null);var events=jdbc.query("SELECT * FROM loyalty_benefit_events WHERE entity_type='BENEFIT' AND entity_id=? AND organization_id=? AND branch_id=? ORDER BY revision DESC LIMIT 101",(r,n)->new Event(r.getInt("revision"),r.getString("action"),r.getString("reason"),r.getString("snapshot"),r.getTimestamp("recorded_at_utc").toLocalDateTime().atOffset(ZoneOffset.UTC).toString()),id,s.organization(),s.branch());return new Detail(row,events.stream().limit(100).toList(),events.size()>100,s.configure());}
    private Queue requests(Scope s,String state,int page,boolean own){
        var args=new ArrayList<Object>(List.of(s.organization()));String query=REQUESTS;
        if(own){query+=" AND r.client_id=?";args.add(s.client());}else{query+=" AND r.branch_id=?";args.add(s.branch());if(!Set.of("ALL","REQUESTED","FULFILLED","CANCELLED").contains(Objects.toString(state,"")))throw new IllegalArgumentException("Selecciona estado de solicitudes.");if(!state.equals("ALL")){query+=" AND r.status=?";args.add(state);}}
        int size=own?30:25;query+=own?" ORDER BY CASE WHEN r.status='REQUESTED' THEN 0 ELSE 1 END,r.created_at_utc DESC,r.id LIMIT ? OFFSET ?":" ORDER BY r.created_at_utc DESC,r.id LIMIT ? OFFSET ?";args.add(size+1);args.add(page*size);
        var rows=jdbc.queryForList(query,args.toArray()).stream().map(r->request(r,s,own)).toList();return new Queue(rows.stream().limit(size).toList(),page,rows.size()>size,s.manage());
    }
    private Request request(Map<String,Object> r,Scope s,boolean own){UUID id=(UUID)r.get("id");boolean open=r.get("status").equals("REQUESTED"),same=Boolean.TRUE.equals(r.get("same_branch"));return new Request(id,"CAN-"+shortId(id),(UUID)r.get("benefit_id"),(String)r.get("title"),(String)r.get("terms"),r.get("expires_on").toString(),((Number)r.get("points_cost")).intValue(),(String)r.get("status"),((Number)r.get("revision")).intValue(),(String)r.get("branch_name"),own?null:(String)r.get("member_name"),open&&(own||s.manage()&&same),open&&!own&&s.manage()&&same&&r.get("member_status").equals("ACTIVO")&&!LocalDate.parse(r.get("expires_on").toString()).isBefore(today())&&!("SCHEDULED".equals(r.get("appointment_status"))&&((java.sql.Timestamp)r.get("ends_at_utc")).toLocalDateTime().toInstant(ZoneOffset.UTC).isAfter(clock.instant())),LoyaltyBenefitAgendaService.appointment(r));}
    @Transactional(readOnly=true) public Queue queue(Authentication auth,UUID org,UUID branch,String state,int page){checkPage(page);return requests(access.staff(auth,org,branch),state,page,false);}
    public Result catalog(Authentication auth,UUID org,UUID branch,UUID id,CatalogCommand input){
        var s=access.staff(auth,org,branch);if(!s.configure())throw new AccessDeniedException("Solo un gerente autorizado puede configurar beneficios.");
        validate(input.requestId(),input.expectedRevision(),input.confirmed());String reason=text(input.reason(),8,300,false);boolean form=Set.of("CREATE","EDIT").contains(input.action());
        if(!Set.of("CREATE","EDIT","ACTIVATE","DEACTIVATE").contains(input.action())||(id==null)!=input.action().equals("CREATE"))throw new IllegalArgumentException("Revisa la acción del beneficio.");
        String title=text(input.title(),0,100,false),terms=text(input.terms(),0,1000,true);
        if(form&&(title.length()<8||terms.length()<10||!CATEGORIES.contains(Objects.toString(input.category(),""))||!TIERS.contains(Objects.toString(input.minimumTier(),""))||input.pointsCost()==null||input.pointsCost()<1||input.pointsCost()>10000||input.capacity()==null||input.capacity()<1||input.capacity()>10000||input.expiresOn()==null))throw new IllegalArgumentException("Completa condiciones, puntos, cupo, categoría, nivel y caducidad.");
        if(id!=null)load(s,id,false,null);var saved=begin(s,input.requestId(),hash("CATALOG",s.organization(),s.branch(),id,input));if(saved.get("result_id")!=null)return result(input.requestId(),saved);
        var old=id==null?null:load(s,id,true,null);
        if(old==null&&input.expectedRevision()!=0||old!=null&&(old.revision()!=input.expectedRevision()||old.status().equals("INACTIVE")||!input.action().equals("DEACTIVATE")&&!old.status().equals("DRAFT")))throw new ConflictException("El beneficio o su revisión cambió.");
        LocalDate expires=form?input.expiresOn():LocalDate.parse(old.expiresOn());if((form||input.action().equals("ACTIVATE"))&&(expires.isBefore(today())||expires.isAfter(today().plusDays(366))))throw new IllegalArgumentException("Caducidad entre hoy y366 días (Lima).");
        UUID target=id==null?UUID.randomUUID():id;int revision=old==null?0:old.revision()+1;String status=input.action().equals("ACTIVATE")?"ACTIVE":input.action().equals("DEACTIVATE")?"INACTIVE":"DRAFT";
        if(old==null)jdbc.update("INSERT INTO loyalty_benefits(id,organization_id,branch_id,title,terms,category,points_cost,capacity,minimum_tier,expires_on,status) VALUES (?,?,?,?,?,?,?,?,?,?,'DRAFT')",target,s.organization(),s.branch(),title,terms,input.category(),input.pointsCost(),input.capacity(),input.minimumTier(),expires);
        else if(form)jdbc.update("UPDATE loyalty_benefits SET title=?,terms=?,category=?,points_cost=?,capacity=?,minimum_tier=?,expires_on=?,revision=?,updated_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC') WHERE id=?",title,terms,input.category(),input.pointsCost(),input.capacity(),input.minimumTier(),expires,revision,target);
        else jdbc.update("UPDATE loyalty_benefits SET status=?,revision=?,updated_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC') WHERE id=?",status,revision,target);
        event(auth,s,target,"BENEFIT",revision,input.action(),reason,load(s,target,false,null));return finish(s,input.requestId(),target,revision,null);
    }
    public Result ownCommand(Authentication auth,OwnCommand input){
        var s=access.own(auth);validate(input.requestId(),input.expectedRevision(),input.confirmed());
        if(!Objects.equals(s.client(),input.expectedClientId())||!Objects.equals(s.organization(),input.expectedOrganizationId())||input.expectedBranchId()==null)throw new ConflictException("La afiliación cambió. Actualiza beneficios antes de otra operación.");
        if(!Set.of("PREFERENCES","REDEEM","CANCEL").contains(input.action()))throw new IllegalArgumentException("Selecciona una operación propia.");
        if(input.action().equals("CANCEL"))calendar.lockOrganization(s.organization());
        var saved=begin(s,input.requestId(),hash("OWN",s.client(),s.organization(),input));if(saved.get("result_id")!=null)return result(input.requestId(),saved);
        if(!s.branch().equals(input.expectedBranchId()))throw new ConflictException("La sede cambió. El intento no se aplicó en la sede nueva.");
        access.lockClient(s,s.client(),true,false);
        if(input.action().equals("PREFERENCES")){
            if(input.entityId()!=null||input.expectedBalanceRevision()!=null||input.categories()==null||input.categories().isEmpty()||input.categories().size()>3||input.categories().stream().anyMatch(c->!CATEGORIES.contains(Objects.toString(c,"")))||new HashSet<>(input.categories()).size()!=input.categories().size()||!Set.of("NEWEST","COST_ASC").contains(Objects.toString(input.sortOrder(),""))||input.onlyAffordable()==null)throw new IllegalArgumentException("Selecciona categorías, orden y filtro de beneficios.");
            var old=preference(s);if(old.revision()!=input.expectedRevision())throw new ConflictException("Las preferencias cambiaron. Actualiza antes de guardar.");
            var cats=new TreeSet<>(input.categories());jdbc.update("INSERT INTO loyalty_benefit_preferences(client_id,organization_id,branch_id,categories,sort_order,only_affordable,revision) VALUES (?,?,?,?,?,?,?) ON CONFLICT(client_id,organization_id,branch_id) DO UPDATE SET categories=EXCLUDED.categories,sort_order=EXCLUDED.sort_order,only_affordable=EXCLUDED.only_affordable,revision=EXCLUDED.revision",s.client(),s.organization(),s.branch(),String.join(",",cats),input.sortOrder(),input.onlyAffordable(),old.revision()+1);
            event(auth,s,s.client(),"PREFERENCES",old.revision()+1,"SAVE","Preferencias de beneficios propias",preference(s));return finish(s,input.requestId(),s.client(),old.revision()+1,null);
        }
        if(input.categories()!=null||input.sortOrder()!=null||input.onlyAffordable()!=null||input.entityId()==null||input.expectedBalanceRevision()==null||input.expectedBalanceRevision()<0||input.expectedBalanceRevision()>2147483646)throw new IllegalArgumentException("Actualiza el saldo y selecciona el beneficio o solicitud.");
        var bal=balance(s.client(),true);if(bal.revision()!=input.expectedBalanceRevision())throw new ConflictException("El saldo cambió. Actualiza antes de canjear o cancelar.");
        if(input.action().equals("CANCEL"))return close(auth,s,input.requestId(),input.entityId(),input.expectedRevision(),"CANCEL","Cancelación propia de beneficio",bal);
        var benefit=load(s,input.entityId(),true,bal);
        // Re-read after a benefit lock may have waited for another member's request.
        benefit=load(s,input.entityId(),false,bal);
        if(benefit.revision()!=input.expectedRevision()||!benefit.canRequest())throw new ConflictException("Revisa inscripción, nivel, saldo, cupo y vigencia antes de solicitar el beneficio.");
        if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM loyalty_benefit_requests WHERE benefit_id=? AND client_id=? AND status<>'CANCELLED')",Boolean.class,benefit.id(),s.client())))throw new ConflictException("Ya tienes una solicitud no cancelada para este beneficio.");
        UUID id=UUID.randomUUID(),tx=points(auth,s.client(),bal,-benefit.pointsCost(),"Solicitud de beneficio CAN-"+shortId(id));
        jdbc.update("INSERT INTO loyalty_benefit_requests(id,benefit_id,client_id,organization_id,branch_id,points_cost,status,points_transaction_id) VALUES (?,?,?,?,?,?,'REQUESTED',?)",id,benefit.id(),s.client(),s.organization(),s.branch(),benefit.pointsCost(),tx);
        event(auth,s,id,"REQUEST",0,"REDEEM","Solicitud confirmada con puntos",requestRow(s,id,false));return finish(s,input.requestId(),id,0,bal.revision()+1);
    }
    private Map<String,Object> rawRequest(Scope s,UUID id){return jdbc.queryForList("SELECT * FROM loyalty_benefit_requests WHERE id=? AND organization_id=?"+(s.client()==null?" AND branch_id=?":" AND client_id=?"),id,s.organization(),s.client()==null?s.branch():s.client()).stream().findFirst().orElseThrow(()->new ResourceNotFoundException("Solicitud no disponible en este ámbito."));}
    private Request requestRow(Scope s,UUID id,boolean lock){var raw=rawRequest(s,id);if(lock)jdbc.queryForList("SELECT id FROM loyalty_benefit_requests WHERE id=? FOR UPDATE",id);return jdbc.queryForList(REQUESTS+" AND r.id=?",s.organization(),raw.get("id")).stream().map(r->request(r,s,s.client()!=null)).findFirst().orElseThrow();}
    public Result staffCommand(Authentication auth,UUID org,UUID branch,UUID id,StaffCommand input){
        var s=access.staff(auth,org,branch);if(!s.manage())throw new AccessDeniedException("Tu cuenta no permite atender solicitudes de beneficios.");validate(input.requestId(),input.expectedRevision(),input.confirmed());
        if(!Set.of("CANCEL","FULFIL").contains(input.action()))throw new IllegalArgumentException("Selecciona cancelación o cumplimiento.");String reason=text(input.reason(),8,300,false);var raw=rawRequest(s,id);
        calendar.lockOrganization(s.organization());
        var saved=begin(s,input.requestId(),hash("STAFF",s.organization(),s.branch(),id,input));if(saved.get("result_id")!=null)return result(input.requestId(),saved);
        UUID client=(UUID)raw.get("client_id");access.lockClient(s,client,true,input.action().equals("CANCEL"));var bal=input.action().equals("CANCEL")?balance(client,true):null;
        return close(auth,s,input.requestId(),id,input.expectedRevision(),input.action(),reason,bal);
    }
    private Result close(Authentication auth,Scope s,UUID command,UUID id,int revision,String action,String reason,Balance bal){
        var raw=rawRequest(s,id);UUID benefit=(UUID)raw.get("benefit_id"),client=(UUID)raw.get("client_id");
        // Own cancellation may follow a transfer inside this company; lock the original benefit, never another member's client row.
        jdbc.queryForList("SELECT id FROM loyalty_benefits WHERE id=? AND organization_id=? FOR UPDATE",benefit,s.organization());var current=requestRow(s,id,true);
        if(current.revision()!=revision||!current.status().equals("REQUESTED")||action.equals("FULFIL")&&!current.canFulfil()||action.equals("CANCEL")&&!current.canCancel())throw new ConflictException("La solicitud cambió o no permite esta acción en la sede actual.");
        agenda.requestClosing(s.actor().getId(),id,action);UUID refund=null;if(action.equals("CANCEL"))refund=points(auth,client,bal,current.pointsCost(),"Reintegro de beneficio "+current.code());
        jdbc.update("UPDATE loyalty_benefit_requests SET status=?,revision=revision+1,refund_transaction_id=?,updated_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC') WHERE id=?",action.equals("CANCEL")?"CANCELLED":"FULFILLED",refund,id);
        var origin=new Scope(s.actor(),s.organization(),(UUID)raw.get("branch_id"),s.client(),s.configure(),s.manage());
        event(auth,origin,id,"REQUEST",revision+1,action,reason,requestRow(s,id,false));return finish(s,command,id,revision+1,bal==null?null:bal.revision()+1);
    }
    private UUID points(Authentication auth,UUID client,Balance balance,int delta,String reason){
        long next=(long)balance.points()+delta;if(next<0||next>balance.lifetime()||next>Integer.MAX_VALUE||balance.revision()>=Integer.MAX_VALUE)throw new ConflictException("El saldo o su revisión requiere revisión; no se aplicó el movimiento.");
        UUID tx=UUID.randomUUID();if(jdbc.update("UPDATE loyalty_balances SET points_balance=?,revision=revision+1,updated_at_utc=(CURRENT_TIMESTAMP AT TIME ZONE 'UTC') WHERE client_id=?",(int)next,client)!=1)throw new ConflictException("No se encontró el saldo original para este movimiento.");
        jdbc.update("INSERT INTO loyalty_transactions(id,client_id,points_delta,reason,actor_email,created_at_utc) VALUES (?,?,?,?,?,(CURRENT_TIMESTAMP AT TIME ZONE 'UTC'))",tx,client,delta,reason,auth.getName());return tx;
    }
    private Map<String,Object> begin(Scope s,UUID request,String hash){
        jdbc.update("INSERT INTO loyalty_benefit_commands(actor_account_id,request_id,payload_hash,organization_id,branch_id,client_id) VALUES (?,?,?,?,?,?) ON CONFLICT DO NOTHING",s.actor().getId(),request,hash,s.organization(),s.branch(),s.client());
        var row=jdbc.queryForList("SELECT * FROM loyalty_benefit_commands WHERE actor_account_id=? AND request_id=? FOR UPDATE",s.actor().getId(),request).getFirst();
        if(!hash.equals(row.get("payload_hash"))||!s.organization().equals(row.get("organization_id"))||!Objects.equals(s.client(),row.get("client_id"))||s.client()==null&&!s.branch().equals(row.get("branch_id")))throw new ConflictException("Conserva la identidad y contenido del intento anterior.");return row;
    }
    private Result result(UUID request,Map<String,Object> row){return new Result(request,(UUID)row.get("result_id"),((Number)row.get("result_revision")).intValue(),row.get("balance_revision")==null?null:((Number)row.get("balance_revision")).intValue());}
    private Result finish(Scope s,UUID request,UUID entity,int revision,Integer balance){jdbc.update("UPDATE loyalty_benefit_commands SET result_id=?,result_revision=?,balance_revision=? WHERE actor_account_id=? AND request_id=?",entity,revision,balance,s.actor().getId(),request);return new Result(request,entity,revision,balance);}
    private void event(Authentication auth,Scope s,UUID id,String type,int revision,String action,String reason,Object snapshot){jdbc.update("INSERT INTO loyalty_benefit_events(id,entity_id,entity_type,organization_id,branch_id,revision,action,reason,snapshot,actor_account_id) VALUES (?,?,?,?,?,?,?,?,?::jsonb,?)",UUID.randomUUID(),id,type,s.organization(),s.branch(),revision,action,reason,json(snapshot),s.actor().getId());if(type.equals("REQUEST"))notices.request(id,revision,action);audit.recordEvent(auth.getName(),"LOYALTY_BENEFIT_"+action,type,id.toString(),"Revisión="+revision);}
    private String hash(Object... values){return OrderPaymentLedger.hash(json(values));}
    private String json(Object value){try{return mapper.writeValueAsString(value);}catch(JsonProcessingException failure){throw new IllegalStateException("No se pudo conservar el registro del beneficio.",failure);}}
    private static String shortId(UUID id){return id.toString().substring(0,8).toUpperCase(Locale.ROOT);}
    private static void validate(UUID request,int revision,boolean confirmed){if(request==null||revision<0||revision>2147483646||!confirmed)throw new IllegalArgumentException("Actualiza y confirma la operación.");}
    private static void checkPage(int page){if(page<0||page>5000)throw new IllegalArgumentException("Revisa la página.");}
    private LocalDate today(){return LocalDate.now(clock.withZone(ZoneId.of("America/Lima")));}
    private static String text(String value,int min,int max,boolean multiline){String text=value==null?"":value.trim();if(text.length()<min||text.length()>max||text.chars().anyMatch(c->Character.isISOControl(c)&&!(multiline&&(c==10||c==13))))throw new IllegalArgumentException("Revisa los textos y condiciones del beneficio.");return text;}
}
