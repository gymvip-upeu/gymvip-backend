package com.gymvip.service;
import com.gymvip.entity.Account;
import com.gymvip.features.support.application.SupportTicketPolicy;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class SupportTicketPolicyTest {
 @Test void onlyOperatorOrOwnOpenTicketCanBeModified(){
  var owner=UUID.randomUUID();var actor=new Account(owner,"own@example.test","x",Set.of("RECEPCION"),"ACTIVO",false);
  assertTrue(SupportTicketPolicy.canModify(actor,owner,"OPEN"));
  assertFalse(SupportTicketPolicy.canModify(actor,UUID.randomUUID(),"OPEN"));
  assertFalse(SupportTicketPolicy.canModify(actor,owner,"RESOLVED"));
  var admin=new Account(UUID.randomUUID(),"admin@example.test","x",Set.of("SUPER_ADMIN"),"ACTIVO",false);
  assertTrue(SupportTicketPolicy.canModify(admin,owner,"RESOLVED"));
 }
}
