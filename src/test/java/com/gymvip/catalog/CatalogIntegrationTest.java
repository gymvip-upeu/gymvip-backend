package com.gymvip.catalog;

import com.gymvip.dto.CatalogDtos;
import com.gymvip.service.CatalogService;
import com.gymvip.validator.CatalogImageValidator;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gymvip.exception.AccountEmailUnavailableException;
import com.gymvip.exception.AccountNotFoundException;
import com.gymvip.exception.ClientNotFoundException;
import com.gymvip.exception.ClientValidationException;
import com.gymvip.exception.ConflictException;
import com.gymvip.exception.DocumentDuplicateException;
import com.gymvip.exception.DuplicatePlanNameException;
import com.gymvip.exception.GlobalExceptionHandler;
import com.gymvip.exception.InsufficientSupplementStockException;
import com.gymvip.exception.InvalidCredentialsException;
import com.gymvip.exception.InvalidPlanException;
import com.gymvip.exception.LastAdminProtectionException;
import com.gymvip.exception.PlanNotFoundException;
import com.gymvip.exception.ResourceNotFoundException;
import com.gymvip.exception.TooManyRequestsException;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.io.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static com.gymvip.dto.CatalogDtos.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties="spring.config.import=") @AutoConfigureMockMvc
@Import({CatalogIntegrationTest.TimeConfig.class,com.gymvip.support.IsolatedPostgresTestConfiguration.class})
@WithMockUser(username="catalog-admin@example.test",roles="ADMIN")
class CatalogIntegrationTest {
    @Autowired CatalogService catalog;
    @Autowired CatalogImageValidator images;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired MutableClock clock;
    @Autowired com.gymvip.service.MemberWorkspaceService workspace;
    static final String ACTOR="catalog-admin@example.test";
    final UUID adminFixture=UUID.randomUUID(), receptionFixture=UUID.randomUUID();
    static class MutableClock extends Clock {
        Instant now=Instant.parse("2026-11-02T17:00:00Z");
        public ZoneId getZone(){return ZoneOffset.UTC;}
        public Clock withZone(ZoneId zone){return Clock.fixed(now,zone);}
        public Instant instant(){return now;}
    }
    @TestConfiguration static class TimeConfig {@Bean @Primary MutableClock catalogClock(){return new MutableClock();}}
    @BeforeEach void resetClock(){
        clock.now=Instant.parse("2026-11-02T17:00:00Z");
        assignedStaff(adminFixture,ACTOR,"ADMIN_EMPRESA");
        assignedStaff(receptionFixture,"catalog-reception@example.test","RECEPCION");
    }
    private void assignedStaff(UUID id,String email,String role){
        jdbc.update("INSERT INTO accounts(id,email,password_hash,status,organization_id,primary_branch_id) VALUES(?,?,'unused-catalog-fixture','ACTIVO',?,?)",
            id,email,com.gymvip.security.TenantScopeResolver.DEFAULT_ORG_ID,com.gymvip.security.TenantScopeResolver.DEFAULT_BRANCH_ID);
        jdbc.update("INSERT INTO account_roles(account_id,role_id) VALUES(?,?)",id,role);
    }
    @AfterEach void removeOnlyOwnStaffFixtures(){
        jdbc.update("DELETE FROM account_roles WHERE account_id IN (?,?)",adminFixture,receptionFixture);
        jdbc.update("DELETE FROM accounts WHERE id IN (?,?)",adminFixture,receptionFixture);
    }
    MockMultipartFile photo(String name) throws IOException {
        var out=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(10,10,BufferedImage.TYPE_INT_RGB),"png",out);
        return new MockMultipartFile("images",name,"image/png",out.toByteArray());
    }
    SupplementInput input(String name,BigDecimal price,Long version,List<UUID> keep,String main) {
        return new SupplementInput(name,"Marca test","PROTEINA","Pote","900 g","Vainilla","Información del rotulado","Consultar envase",price,"DISPONIBLE",true,true,version,keep,main);
    }
    Supplement create() throws IOException {return catalog.saveSupplement(null,input("Producto "+UUID.randomUUID(),new BigDecimal("150.00"),null,List.of(),"upload:0"),List.of(photo("frontal.png")),ACTOR);}
    PromotionInput offer(Supplement p,BigDecimal amount,LocalDate start,LocalDate end,Long version) {
        return new PromotionInput(p.id(),"Oferta "+UUID.randomUUID(),"Descuento de prueba","No acumulable",amount,start,end,true,true,version,p.version());
    }
    Promotion active(Supplement p){return catalog.savePromotion(null,offer(p,new BigDecimal("135.00"),LocalDate.of(2026,11,1),LocalDate.of(2026,11,15),null),ACTOR);}
    @Test void createWithRealImageStoresHistoryAndSanitizesFilename() throws Exception {
        var body=input("HTTP "+UUID.randomUUID(),new BigDecimal("150.00"),null,List.of(),"upload:0");
        String response=mvc.perform(multipart("/api/v1/catalog/supplements").file(new MockMultipartFile("data","data.json","application/json",json.writeValueAsBytes(body))).file(photo("../frontal.png")))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.images[0].filename").value("frontal.png")).andReturn().getResponse().getContentAsString();
        UUID id=UUID.fromString(json.readTree(response).get("id").asText());assertEquals(1,catalog.supplementHistory(id,0).size());
        var image=catalog.supplement(id,false).images().getFirst();assertEquals("image/png",catalog.image(id,image.id(),false,false).mediaType());
    }
    @Test void requiredFieldsAndPriceAreValidatedBeforePersistence() throws Exception {
        long count=jdbc.queryForObject("SELECT count(*) FROM supplements",Long.class);
        mvc.perform(multipart("/api/v1/catalog/supplements").file(new MockMultipartFile("data","data.json","application/json",json.writeValueAsBytes(input("",BigDecimal.ZERO,null,List.of(),null)))).file(photo("f.png"))).andExpect(status().isBadRequest());
        assertEquals(count,jdbc.queryForObject("SELECT count(*) FROM supplements",Long.class));
    }
    @Test void imageFormatSizeAndMissingPhotoAreValidated() throws Exception {
        assertThrows(IllegalArgumentException.class,()->images.read(new MockMultipartFile("images","fake.png","image/png","<script>bad</script>".getBytes())));
        assertThrows(IllegalArgumentException.class,()->images.read(new MockMultipartFile("images","big.png","image/png",new byte[5*1024*1024+1])));
        assertThrows(IllegalArgumentException.class,()->catalog.saveSupplement(null,input("Sin foto",BigDecimal.TEN,null,List.of(),null),List.of(),ACTOR));
    }
    @Test void updateKeepsOriginalPriceHistoryAndSupportsNewPrincipalImage() throws Exception {
        var first=create();var updated=catalog.saveSupplement(first.id(),input(first.name(),new BigDecimal("180.00"),first.version(),List.of(first.images().getFirst().id()),"upload:0"),List.of(photo("nueva.png")),ACTOR);
        assertEquals("nueva.png",updated.images().getFirst().filename());assertEquals(2,updated.images().size());
        assertTrue(catalog.supplementHistory(first.id(),0).get(1).snapshot().contains("150.00"));
        assertThrows(ConflictException.class,()->catalog.saveSupplement(first.id(),input(first.name(),BigDecimal.TEN,first.version(),List.of(first.images().getFirst().id()),null),List.of(),ACTOR));
    }
    @Test void foreignImageRollsBackMetadataAndImageChanges() throws Exception {
        var p=create();assertThrows(IllegalArgumentException.class,()->catalog.saveSupplement(p.id(),input(p.name(),new BigDecimal("180.00"),p.version(),List.of(UUID.randomUUID()),null),List.of(),ACTOR));
        assertEquals(p.version(),catalog.supplement(p.id(),false).version());assertEquals(new BigDecimal("150.00"),catalog.supplement(p.id(),false).pricePen());
    }
    @Test void hiddenProductsRemainStoredAndSoldOutProductsStayPublished() throws Exception {
        var p=create();var sold=catalog.state(p.id(),new StateInput(p.version(),"AGOTADO",true),ACTOR);assertEquals("AGOTADO",catalog.supplement(p.id(),true).availability());
        catalog.state(p.id(),new StateInput(sold.version(),"AGOTADO",false),ACTOR);assertThrows(ResourceNotFoundException.class,()->catalog.supplement(p.id(),true));assertFalse(catalog.supplement(p.id(),false).published());
    }
    @Test void fixedDiscountProduces165AfterPriceChangesFrom150To180() throws Exception {
        var p=create();var promotion=active(p);var changed=catalog.saveSupplement(p.id(),input(p.name(),new BigDecimal("180.00"),p.version(),List.of(p.images().getFirst().id()),null),List.of(),ACTOR);
        catalog.state(p.id(),new StateInput(changed.version(),"AGOTADO",true),ACTOR);var current=catalog.promotion(promotion.id(),true);
        assertEquals(new BigDecimal("165.00"),current.offerPricePen());assertEquals(new BigDecimal("15.00"),current.savingsPen());assertEquals("AGOTADO",current.supplement().availability());assertTrue(catalog.promotionHistory(promotion.id(),0).getFirst().snapshot().contains("135.00"));
    }
    @Test void catalogPriceCannotInvalidateAnEnabledDiscount() throws Exception {
        var p=create();active(p);assertThrows(ConflictException.class,()->catalog.saveSupplement(p.id(),input(p.name(),new BigDecimal("15.00"),p.version(),List.of(p.images().getFirst().id()),null),List.of(),ACTOR));assertEquals(new BigDecimal("150.00"),catalog.supplement(p.id(),false).pricePen());
    }
    @Test void limaDatesHaveInclusiveLastDayAndDisablePreservesHistory() throws Exception {
        var p=create();var promotion=catalog.savePromotion(null,offer(p,new BigDecimal("135.00"),LocalDate.of(2026,11,3),LocalDate.of(2026,11,10),null),ACTOR);
        assertEquals("PROGRAMADA",promotion.state());assertThrows(ResourceNotFoundException.class,()->catalog.promotion(promotion.id(),true));
        clock.now=Instant.parse("2026-11-03T05:00:00Z");assertEquals("VIGENTE",catalog.promotion(promotion.id(),true).state());
        clock.now=Instant.parse("2026-11-11T04:59:59Z");assertEquals("VIGENTE",catalog.promotion(promotion.id(),true).state());
        clock.now=Instant.parse("2026-11-11T05:00:00Z");assertEquals("FINALIZADA",catalog.promotion(promotion.id(),false).state());assertThrows(ResourceNotFoundException.class,()->catalog.promotion(promotion.id(),true));
        assertEquals("CANCELADA",catalog.deactivatePromotion(promotion.id(),new PromotionCancellation(promotion.version()),ACTOR).state());assertEquals(2,catalog.promotionHistory(promotion.id(),0).size());
    }
    @Test void invalidDatesAndPricesAreRejectedWhilePriorityAllowsOverlappingOffers() throws Exception {
        var p=create();var first=active(p);assertNotEquals(first.id(),active(p).id());
        assertThrows(IllegalArgumentException.class,()->catalog.savePromotion(null,offer(p,new BigDecimal("150.00"),LocalDate.of(2026,12,1),LocalDate.of(2026,12,10),null),ACTOR));
        assertThrows(IllegalArgumentException.class,()->catalog.savePromotion(null,offer(p,BigDecimal.TEN,LocalDate.of(2026,12,10),LocalDate.of(2026,12,1),null),ACTOR));
    }
    @Test void simultaneousPromotionsHaveDistinctIdsAndDeterministicSelection() throws Exception {
        var p=create();var request=offer(p,new BigDecimal("135.00"),LocalDate.of(2026,12,1),LocalDate.of(2026,12,10),null);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var gate=new CountDownLatch(1);
            Callable<UUID> task=()->{gate.await();return catalog.savePromotion(null,request,ACTOR).id();};
            var first=pool.submit(task);var second=pool.submit(task);gate.countDown();
            var one=first.get(30,TimeUnit.SECONDS);var two=second.get(30,TimeUnit.SECONDS);
            assertNotEquals(one,two);
            clock.now=Instant.parse("2026-12-02T17:00:00Z");
            var visible=java.util.stream.IntStream.range(0,100).mapToObj(page->catalog.mobileProducts(page,20,true)).flatMap(List::stream).filter(item->item.id().equals(p.id())).findFirst().orElseThrow();
            assertEquals(java.util.stream.Stream.of(one,two).map(UUID::toString).sorted().findFirst().orElseThrow(),visible.offer().id().toString());
        }
    }
    @Test void staleProductAndPromotionVersionsAreRejected() throws Exception {
        var p=create();var request=offer(p,new BigDecimal("135.00"),LocalDate.of(2026,11,1),LocalDate.of(2026,11,15),null);
        catalog.state(p.id(),new StateInput(p.version(),"AGOTADO",true),ACTOR);assertThrows(ConflictException.class,()->catalog.savePromotion(null,request,ACTOR));
        var current=catalog.supplement(p.id(),false);var promotion=active(current);catalog.deactivatePromotion(promotion.id(),new PromotionCancellation(promotion.version()),ACTOR);
        assertThrows(ConflictException.class,()->catalog.savePromotion(promotion.id(),offer(current,new BigDecimal("135.00"),promotion.startDate(),promotion.endDate(),promotion.version()),ACTOR));
    }
    @Test @WithMockUser(username="catalog-reception@example.test",roles="RECEPCION")
    void receptionCanReadButCannotWrite() throws Exception {
        var p=create();mvc.perform(get("/api/v1/catalog/supplements")).andExpect(status().isOk());
        mvc.perform(multipart("/api/v1/catalog/supplements").file(new MockMultipartFile("data","data.json","application/json",json.writeValueAsBytes(input("No permitido",BigDecimal.TEN,null,List.of(),null)))).file(photo("f.png"))).andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/catalog/supplements/"+p.id()+"/state").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(new StateInput(p.version(),"AGOTADO",true)))).andExpect(status().isForbidden());
    }
    @Test @WithMockUser(username="missing-catalog-account@example.test",roles="RECEPCION")
    void aRoleWithoutARegisteredAccountDoesNotGrantCatalogAccess() throws Exception {
        mvc.perform(get("/api/v1/catalog/supplements")).andExpect(status().isForbidden());
    }
    @Test @WithMockUser(username="catalog-reception@example.test",roles="RECEPCION")
    void branchSelectionDoesNotReplaceAnAssignedReceptionBranch() throws Exception {
        jdbc.update("UPDATE accounts SET primary_branch_id=NULL WHERE id=?",receptionFixture);
        mvc.perform(get("/api/v1/catalog/supplements")
                .param("branchId",com.gymvip.security.TenantScopeResolver.DEFAULT_BRANCH_ID.toString()))
            .andExpect(status().isForbidden());
    }
    @Test @org.springframework.transaction.annotation.Transactional
    void publishedLifecycleReachesMobileApiWithoutMembershipOrDuplicates() throws Exception {
        String memberEmail="catalog-member-"+UUID.randomUUID()+"@example.test";
        var registration=new com.gymvip.dto.RegisterClientRequest("Socio","Catálogo",LocalDate.of(1990,1,1),"PE","DNI",
            String.valueOf(10000000+new java.security.SecureRandom().nextInt(89999999)),null,memberEmail);
        workspace.register(new com.gymvip.service.MemberWorkspaceService.Registration(registration,"Prueba de catálogo sin plan",true),ACTOR);
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM memberships m JOIN clients c ON c.id=m.client_id WHERE c.email=?",Integer.class,memberEmail));
        var body=new SupplementInput("Barra proteica Apple Pie 60 g","Quest","OTROS","Barra individual","60 g","Apple Pie",
            "Barra individual sabor Apple Pie.","Consultar el rotulado del envase.",new BigDecimal("14.00"),"DISPONIBLE",false,true,null,List.of(),"upload:0");
        var p=catalog.saveSupplement(null,body,List.of(photo("apple-pie.png")),ACTOR);
        var reader=org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user(memberEmail).roles("CLIENTE");
        mvc.perform(get("/api/v1/catalog/products").param("size","50").with(reader))
            .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id == '"+p.id()+"')]").isEmpty());
        p=catalog.state(p.id(),new StateInput(p.version(),"DISPONIBLE",true),ACTOR);
        mvc.perform(get("/api/v1/catalog/products").param("size","50").with(reader))
            .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id == '"+p.id()+"')].name").value(org.hamcrest.Matchers.contains("Barra proteica Apple Pie 60 g")))
            .andExpect(jsonPath("$[?(@.id == '"+p.id()+"')].pricePen").value(org.hamcrest.Matchers.contains(14.0)));
        mvc.perform(get("/api/v1/catalog/supplements/"+p.id()+"/images/"+p.images().getFirst().id()).with(reader)).andExpect(status().isOk());
        var changed=new SupplementInput(p.name(),p.brand(),p.category(),p.presentation(),p.netContent(),p.flavor(),
            "Presentación individual actualizada.",p.ingredients(),new BigDecimal("15.00"),"DISPONIBLE",true,true,p.version(),List.of(p.images().getFirst().id()),null);
        p=catalog.saveSupplement(p.id(),changed,List.of(),ACTOR);
        p=catalog.state(p.id(),new StateInput(p.version(),"AGOTADO",true),ACTOR);
        for(int attempt=0;attempt<2;attempt++) mvc.perform(get("/api/v1/catalog/products").param("size","50").with(reader))
            .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id == '"+p.id()+"')].availability").value(org.hamcrest.Matchers.contains("AGOTADO")))
            .andExpect(jsonPath("$[?(@.id == '"+p.id()+"')].description").value(org.hamcrest.Matchers.contains("Presentación individual actualizada.")))
            .andExpect(jsonPath("$[?(@.id == '"+p.id()+"')].pricePen").value(org.hamcrest.Matchers.contains(15.0)));
        assertEquals(0,jdbc.queryForObject("SELECT stock FROM supplements WHERE id=?",Integer.class,p.id()));
        p=catalog.state(p.id(),new StateInput(p.version(),"AGOTADO",false),ACTOR);
        mvc.perform(get("/api/v1/catalog/products").param("size","50").with(reader)).andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.id == '"+p.id()+"')]").isEmpty());
        mvc.perform(get("/api/v1/catalog/supplements/"+p.id()).with(reader)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/catalog/supplements/"+p.id()+"/images/"+p.images().getFirst().id()).with(reader)).andExpect(status().isNotFound());
        assertFalse(catalog.supplement(p.id(),false).published());
    }
    @Test void catalogAllowsPublicClientReadButStillRejectsClientWrites() throws Exception {
        mvc.perform(get("/api/v1/catalog/supplements").with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous())).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/catalog/supplements").with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user("cliente").roles("CLIENTE"))).andExpect(status().isOk());
        mvc.perform(patch("/api/v1/catalog/supplements/"+UUID.randomUUID()+"/state").with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user("cliente").roles("CLIENTE")).contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden());
    }
}
