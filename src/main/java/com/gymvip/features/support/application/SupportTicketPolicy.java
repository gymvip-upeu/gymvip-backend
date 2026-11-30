package com.gymvip.features.support.application;
import com.gymvip.entity.Account;
import com.gymvip.security.StaffAccessPolicy;
import java.util.UUID;
public final class SupportTicketPolicy {
 private SupportTicketPolicy(){}
 public static boolean canModify(Account actor,UUID reporter,String status){
  return StaffAccessPolicy.hasRole(actor,"SUPER_ADMIN") || StaffAccessPolicy.hasRole(actor,"SOPORTE_PLATAFORMA")
   || actor.getId().equals(reporter) && "OPEN".equals(status);
 }
}
