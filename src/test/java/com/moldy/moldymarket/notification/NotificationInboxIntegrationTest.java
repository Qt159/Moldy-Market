package com.moldy.moldymarket.notification;

import com.moldy.moldymarket.notification.domain.NotificationEntity;
import com.moldy.moldymarket.security.jwt.JwtService;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.user.entity.UserStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Instant;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "checkout.expiration.enabled=false", "sePay.bank.name=VCB",
        "sePay.bank.account=0000000001", "sePay.webhook.secret-key=notification-test-only",
        "security.jwt.secret=notification-test-secret-with-at-least-32-bytes",
        "admin.password=notification-test-only", "notifications.outbox.enabled=false"
})
@AutoConfigureMockMvc
@Transactional
@Testcontainers
@DirtiesContext
class NotificationInboxIntegrationTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "create");
    }

    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    @Autowired tools.jackson.databind.ObjectMapper json;
    @PersistenceContext EntityManager em;
    User viewer, other;

    @BeforeEach void fixtures() {
        viewer = user(); other = user();
    }

    @Test void returnsPostgresDataWithCallerScopeAndCursorPagination() throws Exception {
        seed(viewer, "2026-11-20T03:00:00Z", false);
        seed(viewer, "2026-11-20T02:00:00Z", false);
        seed(viewer, "2026-11-20T01:00:00Z", false);
        seed(other, "2026-11-20T04:00:00Z", false);
        var result = mvc.perform(get("/api/v1/notifications").param("limit", "1").header("Authorization", bearer(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].userId").value(viewer.getId().toString()))
                .andExpect(jsonPath("$.data.items[0].message").value("Fixture content"))
                .andExpect(jsonPath("$.data.items[0].read").value(false))
                .andExpect(jsonPath("$.data.items[0].createdAt").value("2026-11-20T03:00:00Z"))
                .andExpect(jsonPath("$.data.limit").value(1)).andExpect(jsonPath("$.data.hasMore").value(true))
                .andReturn();
        String token = json.readTree(result.getResponse().getContentAsString()).at("/data/nextToken").asText();
        mvc.perform(get("/api/v1/notifications").param("limit", "1").param("token", token).header("Authorization", bearer(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].createdAt").value("2026-11-20T02:00:00Z"));
        mvc.perform(get("/api/v1/notifications").param("token", token).header("Authorization", bearer(other)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("PAGINATION_TOKEN_USER_MISMATCH"));
    }

    @Test void filtersDeletedNotificationsBeforePaginating() throws Exception {
        seed(viewer, "2026-11-20T03:00:00Z", true);
        seed(viewer, "2026-11-20T02:00:00Z", false);
        seed(viewer, "2026-11-20T01:00:00Z", false);
        var result = mvc.perform(get("/api/v1/notifications").param("limit", "1").header("Authorization", bearer(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].createdAt").value("2026-11-20T02:00:00Z"))
                .andExpect(jsonPath("$.data.hasMore").value(true)).andReturn();
        String token = json.readTree(result.getResponse().getContentAsString()).at("/data/nextToken").asText();
        mvc.perform(get("/api/v1/notifications").param("limit", "1").param("token", token).header("Authorization", bearer(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].createdAt").value("2026-11-20T01:00:00Z"))
                .andExpect(jsonPath("$.data.hasMore").value(false));
    }

    @Test void readDeleteAndRestorePersistAndReadIsIdempotent() throws Exception {
        var key = seed(viewer, "2026-11-20T01:00:00Z", false);
        String path = "/api/v1/notifications/" + key;
        mvc.perform(patch(path + "/read").header("Authorization", bearer(viewer))).andExpect(status().isNoContent());
        var first = item(key);
        assertThat(first.isRead()).isTrue();
        assertThat(first.getReadAt()).isNotNull();
        mvc.perform(patch(path + "/read").header("Authorization", bearer(viewer))).andExpect(status().isNoContent());
        assertThat(item(key).getReadAt()).isEqualTo(first.getReadAt());
        mvc.perform(patch(path + "/unread").header("Authorization", bearer(viewer))).andExpect(status().isNoContent());
        assertThat(item(key).isRead()).isFalse();
        assertThat(item(key).getReadAt()).isNull();
        mvc.perform(patch(path + "/read").header("Authorization", bearer(viewer))).andExpect(status().isNoContent());
        mvc.perform(delete(path).header("Authorization", bearer(viewer))).andExpect(status().isNoContent());
        mvc.perform(get(path).header("Authorization", bearer(viewer))).andExpect(status().isNotFound());
        mvc.perform(delete(path).header("Authorization", bearer(viewer)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOTIFICATION_ALREADY_DELETED"));
        mvc.perform(patch(path + "/restore").header("Authorization", bearer(viewer))).andExpect(status().isNoContent());
        mvc.perform(get(path).header("Authorization", bearer(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.read").value(true));
        mvc.perform(patch(path + "/restore").header("Authorization", bearer(viewer)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOTIFICATION_NOT_DELETED"));
    }

    @Test void foreignIdsCannotReadOrMutateAndMissingIdsNeverCreateItems() throws Exception {
        var key = seed(viewer, "2026-11-20T01:00:00Z", false);
        String path = "/api/v1/notifications/" + key;
        for (var request : List.of(get(path), patch(path + "/read"), patch(path + "/unread"), delete(path), patch(path + "/restore"))) {
            mvc.perform(request.header("Authorization", bearer(other))).andExpect(status().isNotFound());
        }
        assertThat(item(key).isRead()).isFalse();
        assertThat(item(key).getDeletedAt()).isNull();
        UUID missing = UUID.randomUUID();
        mvc.perform(patch("/api/v1/notifications/" + missing + "/read").header("Authorization", bearer(viewer)))
                .andExpect(status().isNotFound());
        assertThat(item(missing)).isNull();
    }

    @Test void rejectsInvalidCursorsAnonymousAccessAndReadOfDeletedNotification() throws Exception {
        mvc.perform(get("/api/v1/notifications")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/notifications").param("token", "bad token").header("Authorization", bearer(viewer)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PAGINATION_TOKEN"));
        var key = seed(viewer, "2026-11-20T01:00:00Z", true);
        mvc.perform(patch("/api/v1/notifications/" + key + "/read").header("Authorization", bearer(viewer)))
                .andExpect(status().isNotFound());
    }

    User user() {
        var user = new User(); user.setEmail("notifications-" + UUID.randomUUID() + "@example.test");
        user.setFullName("Notification test"); user.setStatus(UserStatus.ACTIVE); em.persist(user); em.flush(); return user;
    }
    String bearer(User user) { return "Bearer " + jwt.generateAccessToken(user); }

    NotificationEntity item(UUID id) {
        em.flush();
        em.clear();
        return em.find(NotificationEntity.class, id);
    }

    UUID seed(User user, String createdAt, boolean deleted) {
        UUID id = UUID.randomUUID();
        Instant timestamp = Instant.parse(createdAt);
        var notification = new NotificationEntity(id, user.getId(), "ORDER_CREATED",
                "Fixture title", "Fixture content", "ORDER", UUID.randomUUID().toString(), timestamp);
        if (deleted) notification.softDelete(timestamp);
        em.persist(notification);
        em.flush();
        return id;
    }
}
