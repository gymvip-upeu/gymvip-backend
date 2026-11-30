package com.gymvip.features.auth.application;

import com.gymvip.entity.Account;
import com.gymvip.features.reporting.application.AuditService;
import com.gymvip.repository.AccountRepository;
import com.gymvip.security.StaffAccessPolicy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.*;

@Service
public class OwnProfileUpdateService {
 private final AccountRepository accounts;private final JdbcTemplate jdbc;private final AuditService audit;
 public OwnProfileUpdateService(AccountRepository accounts,JdbcTemplate jdbc,AuditService audit){this.accounts=accounts;this.jdbc=jdbc;this.audit=audit;}
 @Transactional
 public Account update(String email,String first,String last,String requestedPhone){
  var account=StaffAccessPolicy.actor(accounts,email);
  String phone=requestedPhone==null || requestedPhone.isBlank()?null:requestedPhone.strip();
  if(first==null || first.isBlank() || first.length()>120 || last==null || last.isBlank() || last.length()>120)
   throw new IllegalArgumentException("Completa nombres y apellidos de hasta 120 caracteres.");
  if(phone!=null && !phone.matches("^[0-9+\\-()\\s]{7,20}$")) throw new IllegalArgumentException("El teléfono debe tener un formato válido (7 a 20 caracteres).");
  boolean phoneChanged=!Objects.equals(account.getPhone(),phone);
  account.setFirstName(first.strip());account.setLastName(last.strip());account.setPhone(phone);account.setUpdatedAt(LocalDateTime.now());
  var saved=accounts.saveAndFlush(account);
  var clients=jdbc.queryForList("SELECT id,first_name,last_name,phone FROM clients WHERE account_id=? FOR UPDATE",account.getId());
  for(var client:clients){
   Map<String,String> values=new LinkedHashMap<>();values.put("firstName",first.strip());values.put("lastName",last.strip());values.put("phone",phone);
   UUID change=UUID.randomUUID();Map<String,String> keys=Map.of("firstName","first_name","lastName","last_name","phone","phone");
   for(var entry:values.entrySet()) if(!Objects.equals(client.get(keys.get(entry.getKey())),entry.getValue()))
    jdbc.update("INSERT INTO client_changes(id,change_id,client_id,actor_email,field_name,previous_value,new_value,changed_at_utc) VALUES(?,?,?,?,?,?,?,CURRENT_TIMESTAMP)",UUID.randomUUID(),change,client.get("id"),email,entry.getKey(),client.get(keys.get(entry.getKey())),entry.getValue());
  }
  jdbc.update("UPDATE clients SET first_name=?,last_name=?,phone_verified=CASE WHEN phone IS DISTINCT FROM ? THEN FALSE ELSE phone_verified END,phone=?,version=version+1,updated_at=CURRENT_TIMESTAMP WHERE account_id=?",first.strip(),last.strip(),phone,phone,account.getId());
  // member_identities records the original verified signup; retain that historical evidence.
  // Recovery uses clients.phone_verified, invalidated above when the current number changes.
  audit.recordEvent(email,"UPDATE_OWN_PROFILE","Account",account.getId().toString(),"Datos personales actualizados"+(phoneChanged?"; teléfono pendiente de verificación":""));
  return saved;
 }
}
