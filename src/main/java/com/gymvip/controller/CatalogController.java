package com.gymvip.controller;

import com.gymvip.dto.CatalogDtos;
import com.gymvip.repository.MemberSupplementStock;
import com.gymvip.service.CatalogService;
import com.gymvip.validator.CatalogImageValidator;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.security.TenantScopeResolver;
import com.gymvip.service.SupplementStockService;
import jakarta.validation.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.math.BigDecimal;
import java.util.*;
import static com.gymvip.dto.CatalogDtos.*;

@RestController
@RequestMapping("/api/v1/catalog")
@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','ADMIN','GERENTE_GENERAL','GERENTE','GERENTE_SEDE','RECEPCION','CLIENTE')")
public class CatalogController {
    private final CatalogService service;
    private final ObjectMapper json;
    private final Validator validator;
    private final TenantScopeResolver tenants;
    private final SupplementStockService stock;

    public CatalogController(CatalogService service, ObjectMapper json, Validator validator,
                             TenantScopeResolver tenants, SupplementStockService stock) {
        this.service = service;
        this.json = json;
        this.validator = validator;
        this.tenants = tenants;
        this.stock = stock;
    }

    private MemberSupplementStock scope(Authentication auth, UUID organizationId, UUID branchId) {
        if (isCustomer(auth)) return service.memberStock(auth.getName());
        var actor = tenants.resolveActor(auth);
        if (organizationId != null || tenants.isGlobalPlatformRole(actor)) {
            var selected = tenants.operationalScopeForActor(actor, organizationId, branchId);
            if (selected.branchId() == null) throw new IllegalArgumentException("Selecciona una sede para el catálogo.");
            branchId = selected.branchId();
        }
        UUID branch = tenants.effectiveBranchId(actor, branchId);
        return new MemberSupplementStock(branch, TenantScopeResolver.DEFAULT_BRANCH_ID.equals(branch));
    }

    private void checkProduct(UUID id, Authentication auth, UUID organizationId, UUID branchId) {
        UUID branch = stock.productBranch(id);
        if (isCustomer(auth)) {
            if (!Objects.equals(branch, scope(auth, null, null).branchId())) {
                throw new ResourceNotFoundException("Suplemento no encontrado.");
            }
        } else {
            var actor = tenants.resolveActor(auth);
            if (organizationId != null || tenants.isGlobalPlatformRole(actor)) {
                var selected = tenants.operationalScopeForActor(actor, organizationId, branchId);
                tenants.operationalScopeForActor(actor, selected.organizationId(), branch);
                if (selected.branchId() != null && !selected.branchId().equals(branch))
                    throw new org.springframework.security.access.AccessDeniedException("Suplemento fuera de la sede seleccionada.");
            } else tenants.effectiveBranchId(actor, branch);
        }
    }

    private Promotion checkedPromotion(UUID id, Authentication auth, UUID organizationId, UUID branchId) {
        Promotion item = service.promotion(id, isCustomer(auth));
        checkProduct(item.supplement().id(), auth, organizationId, branchId);
        return item;
    }

    private boolean isCustomer(Authentication auth) {
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_CLIENTE"));
    }

    @GetMapping("/options") public Object options() {
        return Map.of("categories",List.of("PROTEINA","CREATINA","PREENTRENO","AMINOACIDOS","VITAMINAS","OTROS"),"maxImages",5,"maxImageBytes",CatalogImageValidator.MAX_BYTES,"whatsappConfigured",false,"timezone","America/Lima");
    }

    @GetMapping("/products")
    public List<MobileProduct> products(@RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size, @RequestParam(required = false) UUID branchId, @RequestParam(required=false) UUID organizationId, Authentication auth) {
        return service.mobileProductsForBranch(page, size, isCustomer(auth), scope(auth,organizationId,branchId));
    }

    @GetMapping("/supplements")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN_EMPRESA','ADMIN','GERENTE_GENERAL','GERENTE','GERENTE_SEDE','RECEPCION','CLIENTE') or (hasRole('CAJERO') and hasAuthority('orders.dispatch') and hasAuthority('payments.create'))")
    public Page<Supplement> list(@RequestParam(defaultValue="") String query,@RequestParam(defaultValue="") String category,
        @RequestParam(defaultValue="") String availability,@RequestParam(required=false) Boolean published,@RequestParam(required=false) BigDecimal minPrice,@RequestParam(required=false) BigDecimal maxPrice,
        @RequestParam(defaultValue="false") boolean withPromotion,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="12") int size, @RequestParam(required=false) UUID branchId, @RequestParam(required=false) UUID organizationId, Authentication auth) {
        boolean cust = isCustomer(auth);
        if(!cust){
            var actor=tenants.resolveActor(auth);
            if(actor.getRoles()!=null&&actor.getRoles().contains("GERENTE_SEDE")
                    &&(actor.getPrimaryBranchId()==null||branchId!=null&&!Objects.equals(actor.getPrimaryBranchId(),branchId)))
                throw new org.springframework.security.access.AccessDeniedException("Catálogo restringido a tu sede asignada.");
        }
        Boolean filterPublished = cust ? Boolean.TRUE : published;
        return service.supplements(query,category,availability,filterPublished,minPrice,maxPrice,withPromotion,page,size,cust,scope(auth,organizationId,branchId));
    }
    public Page<Supplement> list(String query,String category,String availability,Boolean published,
            BigDecimal minPrice,BigDecimal maxPrice,boolean withPromotion,int page,int size,UUID branchId,Authentication auth) {
        return list(query,category,availability,published,minPrice,maxPrice,withPromotion,page,size,branchId,null,auth);
    }
    @GetMapping("/supplements/{id}") public Supplement detail(@PathVariable UUID id, @RequestParam(required=false) UUID organizationId, @RequestParam(name="branchId",required=false) UUID selectedBranchId, Authentication auth) {checkProduct(id,auth,organizationId,selectedBranchId); return service.supplement(id,isCustomer(auth));}
    private SupplementInput parse(String data) {
        try {
            var input=json.readValue(data,SupplementInput.class);
            if(input==null)throw new IllegalArgumentException("Completa los datos del suplemento.");
            var errors=validator.validate(input);
            if(!errors.isEmpty())throw new IllegalArgumentException(errors.stream().sorted(Comparator.comparing(v->v.getPropertyPath().toString())).map(v->v.getPropertyPath()+": "+v.getMessage()).collect(java.util.stream.Collectors.joining(" · ")));
            return input;
        }catch(JsonProcessingException ex){throw new IllegalArgumentException("Los datos del suplemento no tienen un formato válido.");}
    }
    @PostMapping(value="/supplements",consumes=MediaType.MULTIPART_FORM_DATA_VALUE) @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ADMIN_EMPRESA','GERENTE','GERENTE_GENERAL')")
    public ResponseEntity<Supplement> create(@RequestPart("data") String data,@RequestPart(value="images",required=false) List<MultipartFile> files,@RequestParam(required=false) UUID branchId,@RequestParam(required=false) UUID organizationId, Authentication auth) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.saveSupplement(null,parse(data),files,auth.getName(),scope(auth,organizationId,branchId).branchId()));
    }
    @PutMapping(value="/supplements/{id}",consumes=MediaType.MULTIPART_FORM_DATA_VALUE) @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ADMIN_EMPRESA','GERENTE','GERENTE_GENERAL')")
    public Supplement update(@PathVariable UUID id,@RequestPart("data") String data,@RequestPart(value="images",required=false) List<MultipartFile> files,@RequestParam(required=false) UUID organizationId, @RequestParam(name="branchId",required=false) UUID selectedBranchId, Authentication auth) {
        checkProduct(id,auth,organizationId,selectedBranchId);
        return service.saveSupplement(id,parse(data),files,auth.getName());
    }
    @PatchMapping("/supplements/{id}/state") @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ADMIN_EMPRESA','GERENTE','GERENTE_GENERAL')")
    public Supplement state(@PathVariable UUID id,@Valid @RequestBody StateInput input,@RequestParam(required=false) UUID organizationId, @RequestParam(name="branchId",required=false) UUID selectedBranchId, Authentication auth) {checkProduct(id,auth,organizationId,selectedBranchId); return service.state(id,input,auth.getName());}
    @GetMapping("/supplements/{id}/history") @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ADMIN_EMPRESA','GERENTE','GERENTE_GENERAL')")
    public Object supplementHistory(@PathVariable UUID id,@RequestParam(defaultValue="0") int page, @RequestParam(required=false) UUID organizationId, @RequestParam(name="branchId",required=false) UUID selectedBranchId, Authentication auth) {checkProduct(id,auth,organizationId,selectedBranchId); return service.supplementHistory(id,page);}
    @GetMapping("/supplements/{id}/images/{image}") public ResponseEntity<byte[]> image(@PathVariable UUID id,@PathVariable UUID image,@RequestParam(defaultValue="true") boolean thumbnail, @RequestParam(required=false) UUID organizationId, @RequestParam(name="branchId",required=false) UUID selectedBranchId, Authentication auth) {
        checkProduct(id,auth,organizationId,selectedBranchId);
        var result=service.image(id,image,thumbnail,isCustomer(auth));
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(result.mediaType())).cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff").body(result.bytes());
    }
    @GetMapping("/promotions") public Page<Promotion> promotions(@RequestParam(defaultValue="VIGENTE") String state,@RequestParam(required=false) UUID supplementId,
        @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="12") int size, @RequestParam(required=false) UUID organizationId, @RequestParam(name="branchId",required=false) UUID selectedBranchId, Authentication auth) {return service.promotions(state,supplementId,page,size,isCustomer(auth),scope(auth,organizationId,selectedBranchId));}
    @GetMapping("/promotions/{id}") public Promotion promotion(@PathVariable UUID id, @RequestParam(required=false) UUID organizationId, @RequestParam(name="branchId",required=false) UUID selectedBranchId, Authentication auth) {return checkedPromotion(id,auth,organizationId,selectedBranchId);}
    @PostMapping("/promotions") @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ADMIN_EMPRESA','GERENTE','GERENTE_GENERAL')")
    public ResponseEntity<Promotion> createPromotion(@Valid @RequestBody PromotionInput input,@RequestParam(required=false) UUID organizationId, @RequestParam(name="branchId",required=false) UUID selectedBranchId, Authentication auth) {checkProduct(input.supplementId(),auth,organizationId,selectedBranchId); return ResponseEntity.status(HttpStatus.CREATED).body(service.savePromotion(null,input,auth.getName()));}
    @PutMapping("/promotions/{id}") @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ADMIN_EMPRESA','GERENTE','GERENTE_GENERAL')")
    public Promotion updatePromotion(@PathVariable UUID id,@Valid @RequestBody PromotionInput input,@RequestParam(required=false) UUID organizationId, @RequestParam(name="branchId",required=false) UUID selectedBranchId, Authentication auth) {checkedPromotion(id,auth,organizationId,selectedBranchId); checkProduct(input.supplementId(),auth,organizationId,selectedBranchId); return service.savePromotion(id,input,auth.getName());}
    @PostMapping("/promotions/{id}/deactivate") @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ADMIN_EMPRESA','GERENTE','GERENTE_GENERAL')")
    public Promotion deactivate(@PathVariable UUID id,@Valid @RequestBody PromotionCancellation input,@RequestParam(required=false) UUID organizationId, @RequestParam(name="branchId",required=false) UUID selectedBranchId, Authentication auth) {checkedPromotion(id,auth,organizationId,selectedBranchId); return service.deactivatePromotion(id,input,auth.getName());}
    @GetMapping("/promotions/{id}/history") @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ADMIN_EMPRESA','GERENTE','GERENTE_GENERAL')") public Object promotionHistory(@PathVariable UUID id,@RequestParam(defaultValue="0") int page, @RequestParam(required=false) UUID organizationId, @RequestParam(name="branchId",required=false) UUID selectedBranchId, Authentication auth) {checkedPromotion(id,auth,organizationId,selectedBranchId); return service.promotionHistory(id,page);}

    @GetMapping("/supplements/scan/{code}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','GERENTE','RECEPCION')")
    public Supplement scanProduct(@PathVariable String code, @RequestParam(required=false) UUID organizationId, @RequestParam(name="branchId",required=false) UUID selectedBranchId, Authentication auth) {
        Supplement item = service.scan(code);
        checkProduct(item.id(),auth,organizationId,selectedBranchId);
        return item;
    }

    @PatchMapping("/supplements/{id}/barcode")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN', 'GERENTE', 'RECEPCION')")
    public Supplement updateBarcode(@PathVariable UUID id, @RequestBody Map<String, String> body, @RequestParam(required=false) UUID organizationId, @RequestParam(name="branchId",required=false) UUID selectedBranchId, Authentication auth) {
        checkProduct(id,auth,organizationId,selectedBranchId);
        return service.updateBarcode(id, body != null ? body.get("barcode") : null, auth.getName());
    }
}
