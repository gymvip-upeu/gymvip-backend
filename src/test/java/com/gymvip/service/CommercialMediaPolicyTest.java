package com.gymvip.service;

import com.gymvip.features.media.application.CommercialMediaPolicy;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class CommercialMediaPolicyTest {
    @Test void rejectsCrossCompanyImagesAndExecutableReferences() {
        var jdbc=mock(JdbcTemplate.class);var org=UUID.randomUUID();
        String image="/api/v1/public/media/11111111-1111-4111-8111-111111111111";
        when(jdbc.queryForObject(anyString(),eq(Boolean.class),any(),eq(org))).thenReturn(false);
        assertThrows(org.springframework.security.access.AccessDeniedException.class,()->CommercialMediaPolicy.validate(new ObjectMapper(),jdbc,org,"[]","[\""+image+"\"]",null));
        assertThrows(IllegalArgumentException.class,()->CommercialMediaPolicy.validate(new ObjectMapper(),jdbc,org,"[{\"title\":\"Yoga\",\"videoUrl\":\"javascript:alert(1)\"}]","[]",null));
        assertFalse(CommercialMediaPolicy.isManagedUrl("/api/v1/public/media/../../secret"));
    }
}
