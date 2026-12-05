package com.gymvip.controller;

import com.gymvip.dto.DataExportDtos.MemberPage;
import com.gymvip.dto.DataExportDtos.Page;
import com.gymvip.dto.DataExportDtos.Staff;
import com.gymvip.dto.DataExportDtos.Inventory;
import com.gymvip.dto.DataExportDtos.Asset;
import com.gymvip.dto.DataExportDtos.Kardex;
import com.gymvip.service.DataExportService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/data-export")
@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','ADMIN','GERENTE_GENERAL','GERENTE','GERENTE_SEDE')")
public class DataExportController {
    private final DataExportService exports;
    public DataExportController(DataExportService exports) { this.exports=exports; }

    @GetMapping("/members")
    public ResponseEntity<MemberPage> members(Authentication auth,@RequestParam String scope,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="100") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(exports.members(auth.getName(),scope,organizationId,branchId,page,size));
    }
    @GetMapping("/staff")
    @PreAuthorize("hasAuthority('employees.read')")
    public ResponseEntity<Page<Staff>> staff(Authentication auth,@RequestParam String scope,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="100") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(exports.staff(auth.getName(),scope,organizationId,branchId,page,size));
    }
    @GetMapping("/inventory")
    @PreAuthorize("hasAuthority('inventory.read')")
    public ResponseEntity<Page<Inventory>> inventory(Authentication auth,@RequestParam String scope,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="100") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(exports.inventory(auth.getName(),scope,organizationId,branchId,page,size));
    }
    @GetMapping("/assets")
    @PreAuthorize("hasAuthority('inventory.read')")
    public ResponseEntity<Page<Asset>> assets(Authentication auth,@RequestParam String scope,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="100") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(exports.assets(auth.getName(),scope,organizationId,branchId,page,size));
    }
    @GetMapping("/kardex")
    @PreAuthorize("hasAuthority('inventory.read')")
    public ResponseEntity<Page<Kardex>> kardex(Authentication auth,@RequestParam String scope,
            @RequestParam(required=false) UUID organizationId,@RequestParam(required=false) UUID branchId,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="100") int size) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(exports.kardex(auth.getName(),scope,organizationId,branchId,page,size));
    }
}
