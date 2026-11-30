package com.gymvip.features.attendance.api;
import com.gymvip.features.attendance.application.AttendanceTerminalService;
import com.gymvip.security.TenantScopeResolver;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.qrcode.QRCodeWriter;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.*;
@RestController
@RequestMapping("/api/v1/attendance/terminals")
public class AttendanceQrController {
    private final AttendanceTerminalService terminals;
    private final TenantScopeResolver tenants;
    public AttendanceQrController(AttendanceTerminalService terminals,TenantScopeResolver tenants){this.terminals=terminals;this.tenants=tenants;}
    @GetMapping("/{id}/challenge-qr")
    @PreAuthorize("hasAuthority('attendance.manage')")
    public Map<String,Object> challenge(@PathVariable UUID id,Authentication auth,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId) throws com.google.zxing.WriterException {
        var terminal=terminals.getTerminal(id);
        var branch=terminal.venueId()==null?TenantScopeResolver.DEFAULT_BRANCH_ID:terminal.venueId();
        var selected=tenants.operationalScope(auth,organizationId,branchId);
        tenants.operationalScope(auth,selected.organizationId(),branch);
        if(selected.branchId()!=null && !selected.branchId().equals(branch))
            throw new org.springframework.security.access.AccessDeniedException("La terminal pertenece a otra sede.");
        var challenge=terminals.generateChallenge(id,auth.getName());
        var matrix=new QRCodeWriter().encode(challenge.challengeToken(),BarcodeFormat.QR_CODE,1,1);
        List<String> rows=new ArrayList<>();
        for(int y=0;y<matrix.getHeight();y++) {StringBuilder row=new StringBuilder();for(int x=0;x<matrix.getWidth();x++) row.append(matrix.get(x,y)?'1':'0');rows.add(row.toString());}
        return Map.of("matrix",rows,"expiresAtUtc",challenge.expiresAtUtc(),"refreshIntervalSeconds",challenge.refreshIntervalSeconds());
    }
}
