package com.gymvip.service;

import com.gymvip.dto.RegisterClientRequest;
import com.gymvip.dto.ClientDetailResponse;
import com.gymvip.dto.ClientResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.UUID;

public interface ClientService {
    ClientResponse registerClient(RegisterClientRequest request, String actorEmail);
    Page<ClientResponse> searchClients(String query, Pageable pageable);
    ClientDetailResponse getClientById(UUID id);
    ClientDetailResponse getClientByMemberCode(String memberCode);
    ClientDetailResponse getClientById(UUID id, com.gymvip.security.TenantScopeResolver.OperationalScope scope);
    ClientDetailResponse getClientByMemberCode(String memberCode, com.gymvip.security.TenantScopeResolver.OperationalScope scope);
    Page<ClientResponse> searchClients(String query, Pageable pageable, com.gymvip.security.TenantScopeResolver.OperationalScope scope);
    ClientResponse registerClient(RegisterClientRequest request, String actorEmail, UUID branchId);
}
