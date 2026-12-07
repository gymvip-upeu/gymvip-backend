package com.gymvip.controller;

import com.gymvip.service.SupplementPosService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.UUID;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SupplementPosQuantityContractTest {
    final SupplementPosService service = mock(SupplementPosService.class);
    final UUID company = UUID.randomUUID(), branch = UUID.randomUUID();
    MockMvc mvc;

    @BeforeEach void fixture() {
        mvc = MockMvcBuilders.standaloneSetup(new SupplementPosController(service)).build();
    }

    String body(String quantity) {
        return "{\"requestId\":\"" + UUID.randomUUID() + "\",\"clientId\":\"" + UUID.randomUUID()
            + "\",\"items\":[{\"supplementId\":\"" + UUID.randomUUID() + "\",\"quantity\":" + quantity + "}]}";
    }

    @ParameterizedTest @ValueSource(strings={"1.5", "20.9", "1e1", "\"2\"", "null", "0", "21"})
    void invalidQuantityIsRejectedBeforeCreatingAnOrder(String quantity) throws Exception {
        mvc.perform(post("/api/v1/admin/orders/pos").param("organizationId", company.toString())
            .param("branchId", branch.toString()).contentType("application/json").content(body(quantity)))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @ParameterizedTest @ValueSource(ints={1,20})
    void integerBoundsReachTheService(int quantity) throws Exception {
        mvc.perform(post("/api/v1/admin/orders/pos").param("organizationId", company.toString())
            .param("branchId", branch.toString()).contentType("application/json").content(body(Integer.toString(quantity))))
            .andExpect(status().isCreated());
        verify(service).create(isNull(), eq(company), eq(branch), argThat(request -> request.items().getFirst().quantity() == quantity));
    }
}
