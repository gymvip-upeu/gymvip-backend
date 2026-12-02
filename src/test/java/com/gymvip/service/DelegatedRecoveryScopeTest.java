package com.gymvip.service;
import com.gymvip.entity.Account;
import com.gymvip.repository.AccountRepository;
import com.gymvip.security.AccountPasswordPolicy;
import com.gymvip.service.AuthService;
import com.gymvip.security.CredentialDelegationPolicy;
import com.gymvip.service.DelegatedRecoveryService;
import com.gymvip.service.MemberAccessEmailDispatcher;
import com.gymvip.service.OwnEmailChangeService;
import com.gymvip.service.OwnProfileUpdateService;
import com.gymvip.service.PasswordResetService;
import com.gymvip.service.AuditService;
import com.gymvip.security.TenantScopeResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;
class DelegatedRecoveryScopeTest {
 @Test void legacyCoachUsesTheSameEffectiveBranchAsTheActor() {
  var accounts=mock(AccountRepository.class); var scopes=mock(TenantScopeResolver.class);
  var passwords=mock(PasswordEncoder.class);var reset=mock(PasswordResetService.class);var audit=mock(AuditService.class);
  var actor=new Account(UUID.randomUUID(),"manager@example.test","hash",Set.of("GERENTE_SEDE"),"ACTIVO",false);
  var target=new Account(UUID.randomUUID(),"coach@example.test","hash",Set.of("ENTRENADOR"),"ACTIVO",false);
  actor.setPrimaryBranchId(TenantScopeResolver.DEFAULT_BRANCH_ID);
  when(accounts.findByEmailIgnoreCase(actor.getEmail())).thenReturn(Optional.of(actor));when(accounts.findById(target.getId())).thenReturn(Optional.of(target));
  when(passwords.matches("current", "hash")).thenReturn(true);
  when(scopes.operationalScopeForActor(actor,null,null)).thenReturn(new TenantScopeResolver.OperationalScope(TenantScopeResolver.DEFAULT_ORG_ID,TenantScopeResolver.DEFAULT_BRANCH_ID));
  when(scopes.effectiveBranchId(target,null)).thenReturn(TenantScopeResolver.DEFAULT_BRANCH_ID);
  when(scopes.effectiveOrganizationId(target,null)).thenReturn(TenantScopeResolver.DEFAULT_ORG_ID);
  var service=new DelegatedRecoveryService(accounts,scopes,passwords,reset,audit,mock(JdbcTemplate.class));
  assertDoesNotThrow(()->service.request(actor.getEmail(),target.getId(),null,null,"current","Solicitud del titular"));
  verify(reset).requestOwnReset(eq(target.getEmail()),anyString());
  assertThrows(org.springframework.security.access.AccessDeniedException.class,()->service.request(actor.getEmail(),target.getId(),null,null,"incorrecta","Solicitud del titular"));
  when(scopes.effectiveBranchId(target,null)).thenReturn(UUID.randomUUID());
  assertThrows(org.springframework.security.access.AccessDeniedException.class,()->service.request(actor.getEmail(),target.getId(),null,null,"current","Solicitud del titular"));
  verify(reset,times(1)).requestOwnReset(eq(target.getEmail()),anyString());
 }
}
