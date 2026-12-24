package com.moldy.moldymarket.appraisal;

import com.jayway.jsonpath.JsonPath;
import com.moldy.moldymarket.appraiser.entity.Appraiser;
import com.moldy.moldymarket.appraiser.entity.AppraiserCategory;
import com.moldy.moldymarket.category.entity.Category;
import com.moldy.moldymarket.role.entity.Role;
import com.moldy.moldymarket.security.jwt.JwtService;
import com.moldy.moldymarket.store.entity.Store;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.user.entity.UserStatus;
import com.moldy.moldymarket.userrole.entity.UserRole;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "checkout.expiration.enabled=false",
        "security.jwt.secret=shop-product-appraisal-integration-test-secret",
        "admin.password=shop-product-appraisal-test-only",
        "notifications.outbox.enabled=false",
        "app.rate-limit.store=memory"
})
@AutoConfigureMockMvc
@Testcontainers
@DirtiesContext
@Transactional
class ShopProductAppraisalIntegrationTest {

    private static final String PRODUCTS = "/api/v1/products";
    private static final String REQUESTS = "/api/v1/appraisal-requests";
    private static final String ASSIGNMENTS = "/api/v1/appraisal-assignments";
    private static final String REPORTS = "/api/v1/appraisal-reports/assignments";
    private static final String REPORT_ACTIONS = "/api/v1/appraisal-reports";
    private static final String VALID_REPORT = """
            {"description":"Compared similar used phones.",
             "conditionAssessment":"Phone is functional with small scratches.",
             "assessedValue":6500000}
            """;

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16");

    @BeforeAll
    static void migrateCatalog(@Autowired JdbcTemplate jdbc) throws Exception {
        jdbc.execute(Files.readString(Path.of("deploy/sql/20261205-iphone-catalog.sql")));
    }

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "create");
    }

    @Autowired EntityManager em;
    @Autowired JwtService jwt;
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    @Test
    void keepsListingPrivateUntilShopAcceptsTheProposedPrice() throws Exception {
        var electronics = new Category("Test Electronics", null);
        em.persist(electronics);
        var phones = new Category("Test Phones", null, electronics);
        var laptops = new Category("Test Laptops", null, electronics);
        em.persist(phones);
        em.persist(laptops);
        User seller = user("OWNER", "APPRAISER");
        expertise(seller, phones);
        User phoneAppraiser = user("USER", "APPRAISER");
        UUID profileId = expertise(phoneAppraiser, phones);
        User laptopAppraiser = user("USER", "APPRAISER");
        expertise(laptopAppraiser, laptops);

        mvc.perform(get("/api/v1/appraiser/commissions/my")
                .header("Authorization", bearer(phoneAppraiser)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/v1/appraiser/commissions/{id}", UUID.randomUUID())
                .header("Authorization", bearer(phoneAppraiser)))
                .andExpect(status().isNotFound());

        String variantKey = "apple-iphone-16-pro-max-256gb";
        var store = new Store(seller.getId(), "Catalog appraisal shop", "", "Test address");
        em.persist(store);
        em.flush();
        jdbc.update("""
                INSERT INTO catalog_variants (variant_key, category_id, brand, model, storage)
                VALUES (?, ?, 'Apple', 'iPhone 16 Pro Max', '256 GB')
                """, variantKey, phones.getId());
        String listing = """
                {"storeId":"%s","categoryId":"%s","title":"Test phone",
                 "description":"Used phone with original box","price":7000000,
                 "condition":"USED","pricingStrategy":"SELLER_SET","requestAppraisal":true,
                 "catalogVariantKey":"%s","images":["https://example.test/phone.jpg"]}
                """.formatted(store.getId(), phones.getId(), variantKey);
        mvc.perform(post(PRODUCTS).header("Authorization", bearer(seller))
                .contentType(MediaType.APPLICATION_JSON)
                .content(listing.replace(phones.getId().toString(), laptops.getId().toString())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PRODUCT_CATALOG_VARIANT_INVALID"));
        String productId = id(mvc.perform(post(PRODUCTS).header("Authorization", bearer(seller))
                .contentType(MediaType.APPLICATION_JSON).content(listing))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.catalogVariantKey").value(variantKey)));

        mvc.perform(get(PRODUCTS + "/{id}", productId)).andExpect(status().isNotFound());
        mvc.perform(patch(PRODUCTS + "/{id}/status", productId)
                .header("Authorization", bearer(seller)).param("status", "ACTIVE"))
                .andExpect(status().isConflict());

        String requestId = JsonPath.read(mvc.perform(get(REQUESTS + "/market/open")
                .header("Authorization", bearer(phoneAppraiser)).param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].listingId").value(productId))
                .andReturn().getResponse().getContentAsString(), "$.data.content[0].id");
        for (User ineligible : new User[]{laptopAppraiser, seller}) {
            mvc.perform(get(REQUESTS + "/market/open").header("Authorization", bearer(ineligible)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.totalElements").value(0));
        }
        mvc.perform(get(REQUESTS + "/{id}", requestId).header("Authorization", bearer(laptopAppraiser)))
                .andExpect(status().isForbidden());
        mvc.perform(get(REQUESTS + "/{id}", requestId).header("Authorization", bearer(phoneAppraiser)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.listing.title").value("Test phone"));

        claim(requestId, laptopAppraiser).andExpect(status().isForbidden());
        String assignmentId = id(claim(requestId, phoneAppraiser).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("IN_PROGRESS")));
        claim(requestId, phoneAppraiser).andExpect(status().isConflict());
        submitReport(assignmentId, laptopAppraiser, VALID_REPORT).andExpect(status().isForbidden());

        submitReport(assignmentId, phoneAppraiser, VALID_REPORT.replace("6500000", "0"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(PRODUCTS + "/{id}", productId)).andExpect(status().isNotFound());
        String reportId = id(submitReport(assignmentId, phoneAppraiser, VALID_REPORT)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("SUBMITTED"))
                .andExpect(jsonPath("$.data.assessedValue").value(6500000)));
        mvc.perform(get(PRODUCTS + "/{id}", productId)).andExpect(status().isNotFound());
        submitReport(assignmentId, phoneAppraiser, VALID_REPORT).andExpect(status().isConflict());
        mvc.perform(get(REPORTS + "/{id}/history", assignmentId)
                .header("Authorization", bearer(laptopAppraiser)))
                .andExpect(status().isForbidden());
        mvc.perform(get(REPORTS + "/{id}/history", assignmentId)
                .header("Authorization", bearer(phoneAppraiser)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));

        mvc.perform(patch(REPORT_ACTIONS + "/{id}/accept", reportId)
                .header("Authorization", bearer(phoneAppraiser))).andExpect(status().isForbidden());
        mvc.perform(patch(REPORT_ACTIONS + "/{id}/accept", reportId)
                .header("Authorization", bearer(seller))).andExpect(status().isOk());
        mvc.perform(get(PRODUCTS + "/{id}", productId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.price").value(6500000))
                .andExpect(jsonPath("$.data.catalogVariantKey").value(variantKey))
                .andExpect(jsonPath("$.data.verifiedAppraiserId").value(profileId.toString()));
        mvc.perform(get("/api/v1/appraisers/{id}", profileId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(profileId.toString()));
        mvc.perform(get(REQUESTS + "/{id}", requestId).header("Authorization", bearer(seller)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPLETED"));

        em.flush();
        em.clear();
        Number version = JsonPath.read(mvc.perform(get(PRODUCTS + "/{id}", productId)
                .header("Authorization", bearer(seller))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.data.version");
        mvc.perform(put(PRODUCTS + "/{id}", productId).header("Authorization", bearer(seller))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"version":%d,"catalogVariantKey":""}
                        """.formatted(version.longValue())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.catalogVariantKey").doesNotExist())
                .andExpect(jsonPath("$.data.verifiedAppraiserId").doesNotExist())
                .andExpect(jsonPath("$.data.price").value(6500000));
    }

    @Test
    void showsReferenceOnlyForTheExactVariantWithEnoughRecentUsedAsks() throws Exception {
        var root = new Category("Test Electronics", null);
        em.persist(root);
        var phones = new Category("Test Phones", null, root);
        em.persist(phones);
        em.flush();
        var key = "apple-iphone-16-pro-max-256gb";
        var otherKey = "apple-iphone-16-pro-max-512gb";
        for (String storage : new String[]{"256", "512"}) {
            jdbc.update("""
                    INSERT INTO catalog_variants (variant_key, category_id, brand, model, storage)
                    VALUES (?, ?, 'Apple', 'iPhone 16 Pro Max', ?)
                    """, "apple-iphone-16-pro-max-" + storage + "gb", phones.getId(), storage + " GB");
        }
        mvc.perform(get("/api/v1/catalog/variants").param("categoryId", phones.getId().toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].key").value(key))
                .andExpect(jsonPath("$.data[1].key").value(otherKey));

        for (int index = 1; index <= 5; index++) {
            insertObservation(key, index, "USED", "1 day", 10_000_000 + index * 1_000_000);
        }
        insertObservation(key, 5, "USED", "2 days", 50_000_000);
        insertObservation(key, 6, "NEW", "1 day", 50_000_000);
        insertObservation(key, 7, "USED", "31 days", 50_000_000);
        insertObservation(key, 8, "USED", "2 days", 50_000_000);
        insertObservation(otherKey, 8, "USED", "1 day", 50_000_000);

        mvc.perform(get("/api/v1/catalog/variants/{key}/price-references", key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].sampleCount").value(5))
                .andExpect(jsonPath("$.data[0].medianPriceVnd").value(13_000_000))
                .andExpect(jsonPath("$.data[0].samples[0].url").value("https://www.chotot.com/1.htm"));
        mvc.perform(get("/api/v1/catalog/variants/{key}/price-references", otherKey))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
    }

    private void insertObservation(String key, int listingId, String condition, String age, int price) {
        jdbc.update("""
                INSERT INTO catalog_price_observations
                    (source, source_listing_id, observed_at, variant_key, condition, price_kind, price_vnd, source_url)
                VALUES ('CHOTOT', ?, now() - CAST(? AS interval), ?, ?, 'MARKETPLACE_ASK', ?, ?)
                """, Integer.toString(listingId), age, key, condition, price,
                "https://www.chotot.com/" + listingId + ".htm");
    }

    private ResultActions claim(String requestId, User appraiser) throws Exception {
        return mvc.perform(post(ASSIGNMENTS + "/claim/{id}", requestId)
                .header("Authorization", bearer(appraiser)));
    }

    @Test
    void thirdDeclinePausesTheWholeShopAndRequestsResumeAfterCooldown() throws Exception {
        var root = new Category("Test Electronics", null);
        em.persist(root);
        var phones = new Category("Test Phones", null, root);
        em.persist(phones);
        var seller = user("OWNER");
        var appraiser = user("USER", "APPRAISER");
        expertise(appraiser, phones);
        var store = new Store(seller.getId(), "Cooldown shop", "", "Test address");
        em.persist(store);

        String productId = id(createPendingListing(seller, phones, store.getId(), "Test phone")
                .andExpect(status().isCreated()));
        String otherProductId = id(createPendingListing(seller, phones, store.getId(), "Second phone")
                .andExpect(status().isCreated()));
        for (int attempt = 0; attempt < 3; attempt++) {
            String requestId = openRequestForProduct(appraiser, productId);
            String assignmentId = id(claim(requestId, appraiser).andExpect(status().isCreated()));
            String reportId = id(submitReport(assignmentId, appraiser, VALID_REPORT)
                    .andExpect(status().isCreated()));
            mvc.perform(patch(REPORT_ACTIONS + "/{id}/reject", reportId)
                    .header("Authorization", bearer(seller))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"rejectionReason":"The price is too low for this item."}
                            """)).andExpect(status().isOk());
        }
        mvc.perform(get(PRODUCTS + "/{id}", productId)).andExpect(status().isNotFound());
        mvc.perform(get(REQUESTS + "/market/open").header("Authorization", bearer(appraiser)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content").isEmpty());
        createPendingListing(seller, phones, store.getId(), "Phone during cooldown")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("APPRAISAL_SHOP_COOLDOWN"));

        em.flush();
        em.createQuery("update Store s set s.appraisalCooldownUntil = :past where s.id = :id")
                .setParameter("past", Instant.now().minusSeconds(1))
                .setParameter("id", store.getId()).executeUpdate();
        em.clear();
        openRequestForProduct(appraiser, productId);
        openRequestForProduct(appraiser, otherProductId);
        createPendingListing(seller, phones, store.getId(), "Phone after cooldown")
                .andExpect(status().isCreated());
    }

    private String openRequestForProduct(User appraiser, String productId) throws Exception {
        return JsonPath.<java.util.List<String>>read(
                mvc.perform(get(REQUESTS + "/market/open").header("Authorization", bearer(appraiser)))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(),
                "$.data.content[?(@.listingId == '%s')].id".formatted(productId)).get(0);
    }

    @Test
    void cancellingARequestKeepsTheListingHiddenAndRemovesItFromTheQueue() throws Exception {
        var electronics = new Category("Test Electronics", null);
        em.persist(electronics);
        var phones = new Category("Test Phones", null, electronics);
        em.persist(phones);
        var seller = user("OWNER");
        var appraiser = user("USER", "APPRAISER");
        expertise(appraiser, electronics);

        String productId = createPendingListing(seller, phones);
        String requestId = JsonPath.read(mvc.perform(get(REQUESTS + "/market/open")
                .header("Authorization", bearer(appraiser)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].listingId").value(productId))
                .andReturn().getResponse().getContentAsString(), "$.data.content[0].id");

        mvc.perform(patch(REQUESTS + "/{id}/cancel", requestId).header("Authorization", bearer(seller)))
                .andExpect(status().isOk());
        mvc.perform(get(REQUESTS + "/market/open").header("Authorization", bearer(appraiser)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").isEmpty());
        mvc.perform(get(PRODUCTS + "/{id}", productId)).andExpect(status().isNotFound());
        mvc.perform(get(PRODUCTS + "/{id}", productId).header("Authorization", bearer(seller)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("HIDDEN"));
    }

    private String createPendingListing(User seller, Category category) throws Exception {
        var store = new Store(seller.getId(), "Test appraisal shop", "", "Test address");
        em.persist(store);
        return id(createPendingListing(seller, category, store.getId(), "Test phone")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("PENDING_APPRAISAL")));
    }

    private ResultActions createPendingListing(User seller, Category category, UUID storeId, String title)
            throws Exception {
        return mvc.perform(post(PRODUCTS)
                .header("Authorization", bearer(seller))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"storeId":"%s","categoryId":"%s","title":"%s",
                         "description":"Used phone with original box","price":7000000,
                         "condition":"USED","pricingStrategy":"SELLER_SET","requestAppraisal":true,
                         "images":["https://example.test/phone.jpg"]}
                        """.formatted(storeId, category.getId(), title)));
    }

    private ResultActions submitReport(String assignmentId, User author, String report) throws Exception {
        return mvc.perform(post(REPORTS + "/{id}", assignmentId)
                .header("Authorization", bearer(author))
                .contentType(MediaType.APPLICATION_JSON)
                .content(report));
    }

    private User user(String... roles) {
        User user = new User();
        user.setEmail(UUID.randomUUID() + "@example.test");
        user.setFullName("Test appraisal participant");
        user.setStatus(UserStatus.ACTIVE);
        em.persist(user);
        for (String name : roles) {
            Role role = em.createQuery("select r from Role r where r.name = :name", Role.class)
                    .setParameter("name", name).getSingleResult();
            em.persist(new UserRole(user, role, null));
        }
        return user;
    }

    private UUID expertise(User user, Category category) {
        Appraiser appraiser = new Appraiser(user.getId());
        appraiser.approve();
        em.persist(appraiser);
        em.persist(new AppraiserCategory(appraiser.getId(), category.getId()));
        return appraiser.getId();
    }

    private String bearer(User user) {
        return "Bearer " + jwt.generateAccessToken(user);
    }

    private String id(ResultActions result) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.data.id");
    }
}
