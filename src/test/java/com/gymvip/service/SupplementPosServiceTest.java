package com.gymvip.service;

import com.gymvip.dto.SupplementOrderDtos.*;
import com.gymvip.dto.SupplementPosRequest;
import com.gymvip.entity.Account;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.repository.MemberSupplementStock;
import com.gymvip.security.TenantScopeResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import java.sql.ResultSet;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SupplementPosServiceTest {
    JdbcTemplate jdbc=mock(JdbcTemplate.class);
    SupplementOrderService orders=mock(SupplementOrderService.class);
    TenantScopeResolver tenants=mock(TenantScopeResolver.class);
    Authentication auth=mock(Authentication.class);
    Account actor=mock(Account.class);
    UUID actorId=UUID.randomUUID(),memberAccount=UUID.randomUUID(),client=UUID.randomUUID(),org=UUID.randomUUID(),branch=UUID.randomUUID(),requestId=UUID.randomUUID(),product=UUID.randomUUID(),orderId=UUID.randomUUID(),cashRegister=UUID.randomUUID();
    AtomicReference<String> storedHash=new AtomicReference<>();
    AtomicReference<UUID> storedOrder=new AtomicReference<>();
    OrderDetailDto order=mock(OrderDetailDto.class);
    SupplementPosService service;
    SupplementPosRequest request(int quantity){return new SupplementPosRequest(requestId,client,List.of(new SupplementPosRequest.Item(product,quantity)),"Venta sintetica");}
    @BeforeEach @SuppressWarnings({"unchecked","rawtypes"}) void fixture()throws Exception{
        service=new SupplementPosService(jdbc,orders,tenants,true);
        when(tenants.resolveActor(auth)).thenReturn(actor);
        when(actor.getId()).thenReturn(actorId);when(actor.getRoles()).thenReturn(Set.of("RECEPCION"));
        when(auth.getName()).thenReturn("staff@example.test");
        doReturn(List.of(new SimpleGrantedAuthority("orders.dispatch"),new SimpleGrantedAuthority("payments.create"))).when(auth).getAuthorities();
        when(tenants.operationalScopeForActor(actor,org,branch)).thenReturn(new TenantScopeResolver.OperationalScope(org,branch));
        when(jdbc.update(startsWith("INSERT INTO supplement_pos_commands"),eq(actorId),eq(requestId),anyString())).thenAnswer(i->{storedHash.compareAndSet(null,i.getArgument(3));return 1;});
        when(jdbc.query(contains("FROM supplement_pos_commands WHERE"),any(RowMapper.class),eq(actorId),eq(requestId))).thenAnswer(i->{
            ResultSet row=mock(ResultSet.class);when(row.getString(1)).thenReturn(storedHash.get());when(row.getObject(2,UUID.class)).thenReturn(storedOrder.get());
            return List.of(((RowMapper)i.getArgument(1)).mapRow(row,0));
        });
        when(jdbc.query(contains("FROM clients c JOIN accounts"),any(RowMapper.class),eq(client),eq(branch),eq(org))).thenReturn(List.of(memberAccount));
        when(jdbc.query(eq("SELECT id FROM cash_registers WHERE branch_id=? AND status='ABIERTA' AND payment_environment='SANDBOX' FOR UPDATE"),any(RowMapper.class),eq(branch))).thenReturn(List.of(cashRegister));
        when(orders.createOrder(eq(memberAccount),eq(client),any(MemberSupplementStock.class),anyList(),any(CheckoutRequest.class),eq("staff@example.test"))).thenReturn(order);
        when(order.id()).thenReturn(orderId);when(orders.getOrderById(orderId)).thenReturn(order);
        when(jdbc.update(startsWith("UPDATE supplement_pos_commands"),eq(orderId),eq(cashRegister),eq(actorId),eq(requestId))).thenAnswer(i->{storedOrder.set(orderId);return 1;});
    }
    @Test void defaultDisabledNeverReadsCustomerOrChangesStock(){
        assertThrows(ConflictException.class,()->new SupplementPosService(jdbc,orders,tenants,false).create(auth,org,branch,request(1)));
        verifyNoInteractions(jdbc,orders,tenants);
    }
    @Test void retryReturnsSameOrderWithoutReservingAgain(){
        assertSame(order,service.create(auth,org,branch,request(2)));
        assertSame(order,service.create(auth,org,branch,request(2)));
        verify(orders,times(1)).createOrder(eq(memberAccount),eq(client),eq(new MemberSupplementStock(branch,false)),anyList(),
            eq(new CheckoutRequest("EFECTIVO_MOSTRADOR","Venta sintetica",null)),eq("staff@example.test"));
        verify(jdbc).update("UPDATE supplement_orders SET payment_environment='SANDBOX' WHERE id=?",orderId);
        verify(jdbc).update("UPDATE supplement_pos_commands SET order_id=?,cash_register_id=? WHERE actor_account_id=? AND request_id=?",orderId,cashRegister,actorId,requestId);
        verify(jdbc).update("UPDATE cash_registers SET revision=revision+1 WHERE id=?",cashRegister);
    }
    @Test void sameRequestCannotChangeQuantityOrNotes(){
        service.create(auth,org,branch,request(1));
        assertThrows(ConflictException.class,()->service.create(auth,org,branch,request(2)));
        var changed=new SupplementPosRequest(requestId,client,request(1).items(),"Otra venta");
        assertThrows(ConflictException.class,()->service.create(auth,org,branch,changed));
        verify(orders,times(1)).createOrder(any(),any(),any(),anyList(),any(),anyString());
    }
    @Test void replayRechecksCurrentMemberScope(){
        service.create(auth,org,branch,request(1));
        when(jdbc.query(contains("FROM clients c JOIN accounts"),any(RowMapper.class),eq(client),eq(branch),eq(org))).thenReturn(List.of());
        assertThrows(ResourceNotFoundException.class,()->service.create(auth,org,branch,request(1)));
    }
    @Test void missingAccountIsRejectedBeforeReservation(){
        when(jdbc.query(contains("FROM clients c JOIN accounts"),any(RowMapper.class),eq(client),eq(branch),eq(org))).thenReturn(List.of());
        assertThrows(ResourceNotFoundException.class,()->service.create(auth,org,branch,request(1)));
        verifyNoInteractions(orders);
    }
    @Test void platformAndClientRolesCannotOperateEvenWithBothPermissions(){
        for(String role:List.of("SUPER_ADMIN","SOPORTE_PLATAFORMA","CLIENTE","AUDITOR")){
            when(actor.getRoles()).thenReturn(Set.of(role));
            assertThrows(AccessDeniedException.class,()->service.create(auth,org,branch,request(1)));
        }
        verifyNoInteractions(jdbc,orders);
    }
    @Test void dispatchPermissionDoesNotGrantCashCreation(){
        doReturn(List.of(new SimpleGrantedAuthority("orders.dispatch"))).when(auth).getAuthorities();
        assertThrows(AccessDeniedException.class,()->service.create(auth,org,branch,request(1)));
        verifyNoInteractions(jdbc,orders);
    }
    @Test void branchManagerCannotBroadenItsScopeWithACorporateRole(){
        when(actor.getRoles()).thenReturn(Set.of("GERENTE_SEDE","ADMIN"));
        when(actor.getPrimaryBranchId()).thenReturn(branch);
        assertThrows(AccessDeniedException.class,()->service.create(auth,org,UUID.randomUUID(),request(1)));
        verifyNoInteractions(jdbc,orders);
        assertSame(order,service.create(auth,org,branch,request(1)));
    }
    @Test void quantitiesDuplicateLinesAndMissingBranchCannotWrite(){
        assertThrows(IllegalArgumentException.class,()->service.create(auth,org,null,request(1)));
        assertThrows(IllegalArgumentException.class,()->service.create(auth,org,branch,request(0)));
        assertThrows(IllegalArgumentException.class,()->service.create(auth,org,branch,request(21)));
        var duplicate=new SupplementPosRequest(requestId,client,List.of(new SupplementPosRequest.Item(product,1),new SupplementPosRequest.Item(product,1)),null);
        assertThrows(IllegalArgumentException.class,()->service.create(auth,org,branch,duplicate));
        verifyNoInteractions(jdbc,orders);
    }
}
