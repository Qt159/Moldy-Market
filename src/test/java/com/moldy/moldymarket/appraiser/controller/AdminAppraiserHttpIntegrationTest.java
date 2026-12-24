package com.moldy.moldymarket.appraiser.controller;

import com.moldy.moldymarket.appraiser.entity.Appraiser;
import com.moldy.moldymarket.appraiser.entity.AppraiserCategory;
import com.moldy.moldymarket.category.entity.Category;
import com.moldy.moldymarket.role.entity.Role;
import com.moldy.moldymarket.security.jwt.JwtService;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.user.entity.UserStatus;
import com.moldy.moldymarket.userrole.entity.UserRole;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "checkout.expiration.enabled=false",
        "security.jwt.secret=admin-appraiser-integration-test-secret",
        "admin.password=admin-appraiser-integration-test-only",
        "notifications.outbox.enabled=false"
})
@AutoConfigureMockMvc
@Transactional
@Testcontainers
@DirtiesContext
class AdminAppraiserHttpIntegrationTest {
    private static final String PATH = "/api/v1/admin/appraisers/{id}";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "create");
    }

    @Autowired EntityManager em;
    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;

    private String adminToken;
    private String userToken;
    private UUID appraiserId;

    @BeforeEach
    void setup() {
        User admin = createUser("ADMIN");
        User user = createUser("USER");
        var appraiser = new Appraiser(user.getId());
        appraiser.updateProfile("Vintage cameras", null);
        em.persist(appraiser);
        Category category = em.createQuery("select c from Category c order by c.id", Category.class)
                .setMaxResults(1).getSingleResult();
        em.persist(new AppraiserCategory(appraiser.getId(), category.getId()));
        em.flush();
        em.clear();
        adminToken = "Bearer " + jwt.generateAccessToken(admin);
        userToken = "Bearer " + jwt.generateAccessToken(user);
        appraiserId = appraiser.getId();
    }

    @Test
    void returnsTheProfileAndCategoriesToAdmin() throws Exception {
        mvc.perform(get(PATH, appraiserId).header("Authorization", adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profile.id").value(appraiserId.toString()))
                .andExpect(jsonPath("$.data.profile.fullName").value("USER fixture"))
                .andExpect(jsonPath("$.data.profile.bio").value("Vintage cameras"))
                .andExpect(jsonPath("$.data.profile.status").value("PENDING"))
                .andExpect(jsonPath("$.data.profile.categories[0].categoryName").isNotEmpty());
    }

    @Test
    void protectsDetailsAndWritesAndReturnsNotFoundForAnUnknownId() throws Exception {
        mvc.perform(get(PATH, appraiserId)).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH, appraiserId).header("Authorization", userToken))
                .andExpect(status().isForbidden());
        mvc.perform(patch(PATH + "/approve", appraiserId).header("Authorization", userToken))
                .andExpect(status().isForbidden());
        mvc.perform(get(PATH, UUID.randomUUID()).header("Authorization", adminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("APPRAISER_NOT_FOUND"));
    }

    @Test
    void approvesSuspendsWithADateAndResumes() throws Exception {
        mvc.perform(patch(PATH + "/approve", appraiserId).header("Authorization", adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));

        mvc.perform(patch(PATH + "/approve", appraiserId).header("Authorization", adminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("APPRAISER_STATUS_INVALID_FOR_UPDATE"));

        Instant until = Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        mvc.perform(patch(PATH + "/suspend", appraiserId).header("Authorization", adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"reason":"Review needed","suspensionUntil":"%s"}
                                """.formatted(until)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUSPENDED"));
        em.flush();
        em.clear();
        mvc.perform(get(PATH, appraiserId).header("Authorization", adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.suspensionReason").value("Review needed"))
                .andExpect(jsonPath("$.data.suspensionUntil").value(until.toString()));

        mvc.perform(patch(PATH + "/resume", appraiserId).header("Authorization", adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.suspensionReason").isEmpty());
    }

    @Test
    void rejectsOnlyWithAReasonAndReturnsItInTheDetail() throws Exception {
        mvc.perform(patch(PATH + "/reject", appraiserId).header("Authorization", adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(patch(PATH + "/reject", appraiserId).header("Authorization", adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rejectionReason\":\"Evidence is incomplete\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"));

        mvc.perform(get(PATH, appraiserId).header("Authorization", adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profile.status").value("REJECTED"))
                .andExpect(jsonPath("$.data.rejectionReason").value("Evidence is incomplete"));
    }

    private User createUser(String roleName) {
        var user = new User();
        user.setEmail(UUID.randomUUID() + "@example.test");
        user.setFullName(roleName + " fixture");
        user.setStatus(UserStatus.ACTIVE);
        em.persist(user);
        var role = em.createQuery("select r from Role r where r.name = :name", Role.class)
                .setParameter("name", roleName).getSingleResult();
        em.persist(new UserRole(user, role, null));
        return user;
    }
}
