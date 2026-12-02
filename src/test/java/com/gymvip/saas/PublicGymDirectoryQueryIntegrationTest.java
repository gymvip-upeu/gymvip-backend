package com.gymvip.saas;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.transaction.BeforeTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * PostgreSQL/Flyway + API regression matrix; run in CI, never against production.
 * 1. Uncached 1/25/100-company fixtures: list <=4 executed SQL, detail <=6, independent of N.
 * 2. Detail resolves UUID/code/slug (including case) directly, with bound values and LIMIT 1.
 * 3. Organization/profile/branch visibility is required for list and detail, otherwise 404.
 * 4. Only the selected organization's public branches/reviews/promotions are returned.
 * 5. Existing literal filters, response projections and malformed profile JSON remain compatible.
 * 6. Existing anonymous public GET/CORS contract remains unchanged; no paging envelope or cache added.
 *
 * Only getConnection is spied: every SQL statement still executes against real PostgreSQL.
 * The statement proxy counts execute* calls solely during MockMvc.perform, after fixtures and
 * persistence-context clearing; it never records bound values. @Transactional rolls fixtures back.
 * These query budgets are structural assertions, not a latency or delivery benchmark.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class PublicGymDirectoryQueryIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entities;
    @MockitoSpyBean DataSource dataSource;

    private final ThreadLocal<List<String>> executing = new ThreadLocal<>();
    private String fixtureTag;
    private UUID publishedAuthor;
    private UUID hiddenAuthor;

    @BeforeTransaction
    void observeRealConnectionsBeforeTheTransactionStarts() throws Exception {
        doAnswer(invocation -> counted((Connection) invocation.callRealMethod())).when(dataSource).getConnection();
    }

    @BeforeEach
    void prepareFixtureIdentity() {
        fixtureTag = UUID.randomUUID().toString().substring(0, 12);
        publishedAuthor = author();
        hiddenAuthor = author();
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 25, 100})
    void listAndDetailHaveAConstantExecutedSqlBudget(int size) throws Exception {
        List<Gym> gyms = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            Gym gym = gym("Directory " + fixtureTag + " " + String.format("%03d", i));
            branch(gym.id(), "Visible venue", true, "ACTIVO", city(), "District");
            branch(gym.id(), "Hidden venue", false, "ACTIVO", city(), "District");
            review(gym.id(), publishedAuthor, "PUBLICADA", 4, "Public review");
            review(gym.id(), hiddenAuthor, "OCULTA_MODERACION", 1, "Private moderation fixture");
            promotion(gym.id(), "ACTIVA", false, "Current promotion");
            promotion(gym.id(), "PAUSADA", false, "Paused promotion");
            promotion(gym.id(), "ACTIVA", true, "Expired promotion");
            gyms.add(gym);
        }

        Measured list = request(get("/api/v1/public/gyms").param("city", city()), 200);
        assertEquals(size, list.body().size());
        assertBudget(list, 4);
        for (JsonNode row : list.body()) {
            assertEquals(1, row.path("branches").size());
            assertEquals(1, row.path("reviewsCount").asInt());
            assertEquals(4, row.path("avgRating").asInt());
            assertEquals(1, row.path("activeGroupPromosCount").asInt());
            assertFalse(row.has("taxId"));
            assertFalse(row.has("draftPayloadJson"));
        }

        Measured detail = request(get("/api/v1/public/gyms/{identifier}", gyms.get(0).slug()), 200);
        assertEquals(gyms.get(0).id().toString(), detail.body().path("id").asText());
        assertBudget(detail, 6);
        assertDirectDetailSelection(detail);
        assertEquals(1, detail.body().path("reviews").size());
        assertEquals("Public review", detail.body().path("reviews").get(0).path("comment").asText());
        assertFalse(detail.body().path("reviews").get(0).has("authorAccountId"));
        assertEquals(1, detail.body().path("groupPromotions").size());
        assertEquals("Current promotion", detail.body().path("groupPromotions").get(0).path("title").asText());

        Measured one = request(get("/api/v1/public/gyms").param("city", city()).param("q", gyms.get(0).name()), 200);
        assertEquals(1, one.body().size());
        assertBudget(one, 4);
    }

    @Test
    void detailAcceptsUuidCodeAndSlugWithoutLoadingOtherOrganizations() throws Exception {
        Gym selected = gym("Chosen directory fixture");
        branch(selected.id(), "Chosen venue", true, "ACTIVO", city(), "District");
        Gym other = gym("Other directory fixture");
        branch(other.id(), "Other venue", true, "ACTIVO", city(), "District");
        review(other.id(), publishedAuthor, "PUBLICADA", 1, "Unrelated organization review");
        promotion(other.id(), "ACTIVA", false, "Unrelated promotion");
        for (String identifier : List.of(selected.id().toString().toUpperCase(), selected.code().toUpperCase(), selected.slug().toUpperCase())) {
            Measured result = request(get("/api/v1/public/gyms/{identifier}", identifier), 200);
            assertEquals(selected.id().toString(), result.body().path("id").asText());
            assertEquals(selected.id().toString(), result.body().path("branches").get(0).path("organizationId").asText());
            assertTrue(result.body().path("reviews").isEmpty());
            assertTrue(result.body().path("groupPromotions").isEmpty());
            assertBudget(result, 6);
            assertDirectDetailSelection(result);
        }
        Measured missing = request(get("/api/v1/public/gyms/{identifier}", "missing-' OR '1'='1"), 404);
        assertBudget(missing, 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"UNPUBLISHED", "INACTIVE", "BORRADOR", "OCULTO", "NO_BRANCH", "HIDDEN_BRANCH", "INACTIVE_BRANCH"})
    void nonPublicOrganizationsCannotBeListedOrResolved(String state) throws Exception {
        Gym gym = gym("Private visibility fixture");
        if (!state.equals("NO_BRANCH")) branch(gym.id(), "Visibility venue", !state.equals("HIDDEN_BRANCH"),
                state.equals("INACTIVE_BRANCH") ? "INACTIVO" : "ACTIVO", city(), "District");
        if (state.equals("UNPUBLISHED")) jdbc.update("UPDATE organizations SET is_published=FALSE WHERE id=?", gym.id());
        if (state.equals("INACTIVE")) jdbc.update("UPDATE organizations SET status='INACTIVO' WHERE id=?", gym.id());
        if (state.equals("BORRADOR") || state.equals("OCULTO")) jdbc.update(
                "UPDATE organization_commercial_profiles SET publish_status=? WHERE organization_id=?", state, gym.id());

        assertTrue(request(get("/api/v1/public/gyms").param("city", city()), 200).body().isEmpty());
        for (String identifier : List.of(gym.id().toString(), gym.code(), gym.slug())) {
            assertBudget(request(get("/api/v1/public/gyms/{identifier}", identifier), 404), 1);
        }
    }

    @Test
    void limitDoesNotChooseAnInvisibleIdentifierCollision() throws Exception {
        Gym invisible = gym("A invisible collision");
        Gym visible = gym("Z visible collision");
        jdbc.update("UPDATE organization_commercial_profiles SET slug=? WHERE organization_id=?", visible.code(), invisible.id());
        branch(invisible.id(), "Hidden collision venue", false, "ACTIVO", city(), "District");
        branch(visible.id(), "Visible collision venue", true, "ACTIVO", city(), "District");
        Measured result = request(get("/api/v1/public/gyms/{identifier}", visible.code()), 200);
        assertEquals(visible.id().toString(), result.body().path("id").asText());
        assertBudget(result, 6);
        assertDirectDetailSelection(result);
    }

    @Test
    void filtersKeepLiteralWildcardsPriceRangesAndMalformedJsonTolerance() throws Exception {
        Gym literal = gym("Literal " + fixtureTag);
        UUID literalBranch = branch(literal.id(), "Sala %_ literal", true, "ACTIVO", city(), "District %_");
        branch(literal.id(), "Sala XY unrelated", true, "ACTIVO", city(), "Other district");
        Gym other = gym("Other " + fixtureTag);
        branch(other.id(), "Sala XY unrelated", true, "ACTIVO", city(), "District AB");
        Gym malformed = gym("Malformed " + fixtureTag);
        branch(malformed.id(), "Malformed venue", true, "ACTIVO", city(), "District");
        jdbc.update("UPDATE organization_commercial_profiles SET reference_plans_json='broken-json',amenities_json='broken-json' WHERE organization_id=?", malformed.id());

        JsonNode query = request(get("/api/v1/public/gyms").param("city", city()).param("q", "%_"), 200).body();
        assertEquals(1, query.size());
        assertEquals(literal.id().toString(), query.get(0).path("id").asText());
        assertEquals(literalBranch.toString(), query.get(0).path("branches").get(0).path("id").asText());
        assertEquals(1, query.get(0).path("branches").size());
        assertEquals(1, request(get("/api/v1/public/gyms").param("city", city()).param("district", "%_"), 200).body().size());
        assertEquals(2, request(get("/api/v1/public/gyms").param("city", city()).param("amenity", "%_")
                .param("minPricePen", "100").param("maxPricePen", "150"), 200).body().size());
        Measured malformedDetail = request(get("/api/v1/public/gyms/{identifier}", malformed.slug()), 200);
        assertTrue(malformedDetail.body().path("minPricePen").isNull());
        assertTrue(malformedDetail.body().path("maxPricePen").isNull());
        assertEquals("broken-json", malformedDetail.body().path("referencePlansJson").asText());
        assertBudget(malformedDetail, 6);
    }

    @Test
    void anonymousPublicCorsAndProjectionRemainCompatible() throws Exception {
        Gym gym = gym("Public contract fixture");
        branch(gym.id(), "Public contract venue", true, "ACTIVO", city(), "District");
        entities.flush(); entities.clear();
        mvc.perform(get("/api/v1/public/gyms").param("city", city()).header("Origin", "https://gymvip.vercel.app"))
                .andExpect(status().isOk())
                .andExpect(result -> {
                    assertEquals("https://gymvip.vercel.app", result.getResponse().getHeader("Access-Control-Allow-Origin"));
                    assertNull(result.getResponse().getHeader("Access-Control-Allow-Credentials"));
                    JsonNode body = json.readTree(result.getResponse().getContentAsByteArray());
                    assertTrue(body.isArray());
                    assertEquals(1, body.size());
                    for (String field : List.of("id", "code", "name", "description", "planTier", "slug", "headline", "tagline", "aboutText",
                            "amenitiesJson", "scheduleJson", "referencePlansJson", "galleryUrlsJson", "servicesJson", "locationReference",
                            "contactWhatsapp", "instagramHandle", "websiteUrl", "minPricePen", "maxPricePen", "branches", "reviewsCount", "avgRating", "activeGroupPromosCount")) {
                        assertTrue(body.get(0).has(field), field);
                    }
                });
    }

    private record Gym(UUID id, String code, String slug, String name) {}
    private record Measured(JsonNode body, List<String> statements) {}
    private String city() { return "DirectoryCity-" + fixtureTag; }

    private Gym gym(String name) {
        UUID id = UUID.randomUUID();
        String code = "dir-" + id;
        String slug = "slug-" + id;
        jdbc.update("INSERT INTO organizations(id,code,name,status,is_published) VALUES (?,?,?,'ACTIVO',TRUE)", id, code, name);
        jdbc.update("""
                INSERT INTO organization_commercial_profiles(organization_id,slug,headline,publish_status,amenities_json,reference_plans_json)
                VALUES (?,?,?,'PUBLICADO','["Pesas","Piscina %_"]','[{"pricePen":99},{"pricePen":149}]')
                """, id, slug, name);
        return new Gym(id, code, slug, name);
    }

    private UUID branch(UUID organization, String name, boolean published, String state, String city, String district) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO branches(id,organization_id,code,name,is_published,status,city,district) VALUES (?,?,?,?,?,?,?,?)",
                id, organization, id.toString(), name, published, state, city, district);
        return id;
    }

    private UUID author() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO accounts(id,email,password_hash) VALUES (?,?,'unused-fixture-hash')", id, id + "@example.test");
        return id;
    }

    private void review(UUID organization, UUID author, String state, int rating, String comment) {
        jdbc.update("""
                INSERT INTO gym_reviews(id,organization_id,author_account_id,rating_overall,rating_cleanliness,rating_equipment,
                rating_attention,rating_value,comment,verified_eligibility_source,status)
                VALUES (?,?,?,?,?,?,?, ?,?,'VERIFIED_ATTENDANCE',?)
                """, UUID.randomUUID(), organization, author, rating, rating, rating, rating, rating, comment, state);
    }

    private void promotion(UUID organization, String state, boolean expired, String title) {
        jdbc.update("""
                INSERT INTO group_promotions(id,organization_id,title,discount_percent,valid_from,valid_until,status)
                VALUES (?,?,?,10,CURRENT_DATE-10,CURRENT_DATE+?,?)
                """, UUID.randomUUID(), organization, title, expired ? -5 : 10, state);
    }

    private Measured request(MockHttpServletRequestBuilder request, int expectedStatus) throws Exception {
        entities.flush(); entities.clear();
        List<String> statements = new ArrayList<>();
        executing.set(statements);
        try {
            var response = mvc.perform(request).andExpect(status().is(expectedStatus)).andReturn().getResponse();
            return new Measured(json.readTree(response.getContentAsByteArray()), List.copyOf(statements));
        } finally { executing.remove(); }
    }

    private void assertBudget(Measured result, int maximum) {
        assertFalse(result.statements().isEmpty(), "The real JDBC statement probe must observe the request");
        assertTrue(result.statements().size() <= maximum,
                () -> "Expected <=" + maximum + " real SQL executions, got " + result.statements().size() + ": " + result.statements());
    }

    private void assertDirectDetailSelection(Measured result) {
        String first = result.statements().get(0).replaceAll("\\s+", " ").toLowerCase(java.util.Locale.ROOT);
        assertTrue(first.contains("limit 1"), "Detail must bound the candidate selection before hydration");
        assertTrue(first.contains("?"), "Detail identifier must be bound, not concatenated");
    }

    private Connection counted(Connection connection) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class}, (proxy, method, args) -> {
            try {
                Object value = method.invoke(connection, args);
                if (value instanceof Statement statement) {
                    String sql = args != null && args.length > 0 && args[0] instanceof String text ? text : null;
                    Class<?> type = statement instanceof CallableStatement ? CallableStatement.class
                            : statement instanceof PreparedStatement ? PreparedStatement.class : Statement.class;
                    return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (statementProxy, operation, values) -> {
                        if (operation.getName().startsWith("execute") && executing.get() != null) {
                            String executed = sql != null ? sql : values != null && values.length > 0 && values[0] instanceof String text ? text : operation.getName();
                            executing.get().add(executed);
                        }
                        try { return operation.invoke(statement, values); }
                        catch (InvocationTargetException failure) { throw failure.getCause(); }
                    });
                }
                return value;
            } catch (InvocationTargetException failure) { throw failure.getCause(); }
        });
    }
}
