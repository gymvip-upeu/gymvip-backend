package com.gymvip.config;

import com.gymvip.entity.Account;
import com.gymvip.repository.AccountRepository;
import com.gymvip.repository.PlanRepository;
import com.gymvip.security.TenantScopeResolver;
import com.gymvip.service.PlanService;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DataInitializerDemoScopeTest {
    @Test void newDevelopmentStaffSeedsHaveExplicitCompanyAndBranchButPlatformHasNoImplicitVenue() {
        var accounts=mock(AccountRepository.class);var plans=mock(PlanRepository.class);
        var encoder=mock(PasswordEncoder.class);when(encoder.encode(anyString())).thenReturn("fixture-hash");
        when(plans.findAll()).thenReturn(Collections.singletonList(null));
        List<Account> saved=new ArrayList<>();when(accounts.save(any(Account.class))).thenAnswer(call->{saved.add(call.getArgument(0));return call.getArgument(0);});
        var initializer=new DataInitializer(accounts,plans,mock(PlanService.class),encoder);
        ReflectionTestUtils.setField(initializer,"activeProfile","test");ReflectionTestUtils.setField(initializer,"devDefaultsEnabled",true);
        initializer.run();assertEquals(4,saved.size());
        for(var account:saved) {
            if(account.getRoles().contains("SUPER_ADMIN")){assertNull(account.getOrganizationId());assertNull(account.getPrimaryBranchId());}
            else {assertEquals(TenantScopeResolver.DEFAULT_ORG_ID,account.getOrganizationId());assertEquals(TenantScopeResolver.DEFAULT_BRANCH_ID,account.getPrimaryBranchId());}
        }
    }
    @Test void existingAccountsAreNeverReassignedByTheInitializer() {
        var accounts=mock(AccountRepository.class);var plans=mock(PlanRepository.class);
        when(accounts.existsByEmailIgnoreCase(anyString())).thenReturn(true);when(plans.findAll()).thenReturn(Collections.singletonList(null));
        new DataInitializer(accounts,plans,mock(PlanService.class),mock(PasswordEncoder.class)).run();
        verify(accounts,never()).save(any());
    }
}
