package com.moldy.moldymarket.notification;

import com.moldy.moldymarket.notification.domain.NotificationEntity;
import com.moldy.moldymarket.notification.infrastructure.NotificationJpaRepository;
import com.moldy.moldymarket.security.jwt.JwtService;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.user.entity.UserStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"checkout.expiration.enabled=false", "sePay.bank.name=VCB",
        "sePay.bank.account=0000000001", "sePay.webhook.secret-key=notification-test-only",
        "security.jwt.secret=notification-test-secret-with-at-least-32-characters",
        "spring.jpa.hibernate.ddl-auto=create-drop", "notifications.outbox.enabled=false"})
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class NotificationInboxIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    @Autowired NotificationJpaRepository notifications;
    @PersistenceContext EntityManager em;
    User viewer;
    User other;

    @BeforeEach void fixtures() {
        notifications.deleteAll();
        viewer = user();
        other = user();
    }

    @Test void returnsNewestFirstAndPaginatesWithinAuthenticatedUser() throws Exception {
        seed(viewer, "2026-11-20T01:00:00Z");
        seed(viewer, "2026-11-20T02:00:00Z");
        seed(viewer, "2026-11-20T03:00:00Z");
        seed(other, "2026-11-20T04:00:00Z");
        String token = bearer(viewer);
        var result = mvc.perform(get("/api/v1/notifications").param("limit", "1").header("Authorization", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].userId").value(viewer.getId().toString()))
                .andExpect(jsonPath("$.data.items[0].message").value("Fixture content"))
                .andExpect(jsonPath("$.data.items[0].createdAt").value("2026-11-20T03:00:00Z"))
                .andExpect(jsonPath("$.data.hasMore").value(true)).andReturn();
        String cursor = new com.fasterxml.jackson.databind.ObjectMapper().readTree(result.getResponse().getContentAsString())
                .at("/data/nextToken").asText();
        mvc.perform(get("/api/v1/notifications").param("limit", "1").param("token", cursor).header("Authorization", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].createdAt").value("2026-11-20T02:00:00Z"));
        mvc.perform(get("/api/v1/notifications").param("token", cursor).header("Authorization", bearer(other)))
                .andExpect(status().isBadRequest());
    }

    @Test void unreadCountReadAllAndOwnershipAreEnforced() throws Exception {
        NotificationEntity note = seed(viewer, "2026-11-20T01:00:00Z");
        mvc.perform(get("/api/v1/notifications/unread-count").header("Authorization", bearer(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value(1));
        mvc.perform(patch("/api/v1/notifications/" + note.getId() + "/read").header("Authorization", bearer(other)))
                .andExpect(status().isNotFound());
        mvc.perform(patch("/api/v1/notifications/read-all").header("Authorization", bearer(viewer)))
                .andExpect(status().isNoContent());
        assertThat(notifications.countUnread(viewer.getId())).isZero();
        mvc.perform(get("/api/v1/notifications")).andExpect(status().isUnauthorized());
    }

    private NotificationEntity seed(User user, String createdAt) {
        return notifications.save(new NotificationEntity(UUID.randomUUID(), user.getId(), "ORDER_CREATED",
                "Fixture title", "Fixture content", "ORDER", UUID.randomUUID().toString(), Instant.parse(createdAt)));
    }

    private User user() {
        User user = new User();
        user.setEmail("notifications-" + UUID.randomUUID() + "@example.test");
        user.setFullName("Notification test");
        user.setStatus(UserStatus.ACTIVE);
        em.persist(user); em.flush(); return user;
    }

    private String bearer(User user) { return "Bearer " + jwt.generateAccessToken(user); }
}
