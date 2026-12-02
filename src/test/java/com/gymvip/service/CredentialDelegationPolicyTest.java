package com.gymvip.service;
import com.gymvip.entity.Account;
import com.gymvip.security.CredentialDelegationPolicy;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CredentialDelegationPolicyTest {
 @Test void protectsPeersPlatformAndSelfWhileAllowingSubordinates() {
  var org=UUID.randomUUID();var platform=a("SUPER_ADMIN",org);var admin=a("ADMIN_EMPRESA",org);var staff=a("RECEPCION",org);var member=a("CLIENTE",org);
  assertTrue(CredentialDelegationPolicy.allowed(platform,admin));
  assertTrue(CredentialDelegationPolicy.allowed(admin,staff));
  assertTrue(CredentialDelegationPolicy.allowed(staff,member));
  assertFalse(CredentialDelegationPolicy.allowed(admin,platform));
  assertFalse(CredentialDelegationPolicy.allowed(admin,a("ADMIN_EMPRESA",org)));
  assertFalse(CredentialDelegationPolicy.allowed(staff,staff));
  assertFalse(CredentialDelegationPolicy.allowed(admin,a("RECEPCION",UUID.randomUUID())));
  assertFalse(CredentialDelegationPolicy.allowed(a("AUDITOR_EMPRESA",org),member));
 }
 @Test void missingScopeDoesNotAuthorizeDelegationThroughTheHistoricalDefaultCompany() {
  assertFalse(CredentialDelegationPolicy.allowed(a("ADMIN_EMPRESA",null),a("RECEPCION",null)));
 }
 private Account a(String role,UUID org){var a=new Account();a.setId(UUID.randomUUID());a.setRoles(Set.of(role));a.setOrganizationId(org);a.setStatus("ACTIVO");return a;}
}
