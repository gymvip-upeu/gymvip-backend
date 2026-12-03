package com.gymvip.controller;

import com.gymvip.integration.ApiPeruDevRucClient;
import com.gymvip.service.CompanyRucLookupService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class PublicCompanyRucController {
    private final CompanyRucLookupService lookup;

    public PublicCompanyRucController(CompanyRucLookupService lookup) {
        this.lookup = lookup;
    }

    public record Request(String ruc) {}

    @PostMapping("/api/v1/public/company-ruc/lookup")
    public ResponseEntity<ApiPeruDevRucClient.Lookup> lookup(@RequestBody(required = false) Request input, HttpServletRequest request) {
        String ip = request.getRemoteAddr();
        var result = lookup.publicLookup(input == null ? null : input.ruc(), ip);
        var response = ResponseEntity.status(ApiPeruDevRucClient.status(result)).cacheControl(CacheControl.noStore());
        if ("RATE_LIMITED".equals(result.code())) response.header(HttpHeaders.RETRY_AFTER, Long.toString(lookup.retryAfter(ip)));
        return response.body(result);
    }
}
