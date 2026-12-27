package com.moldy.moldymarket.user;

import com.moldy.moldymarket.PostgresTestConfiguration;
import com.moldy.moldymarket.common.storage.entity.StoredFile;
import com.moldy.moldymarket.common.storage.enums.FilePurpose;
import com.moldy.moldymarket.common.storage.enums.FileStatus;
import com.moldy.moldymarket.role.entity.Role;
import com.moldy.moldymarket.security.jwt.JwtService;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.user.entity.UserStatus;
import com.moldy.moldymarket.userrole.entity.UserRole;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "security.jwt.secret=postgres-integration-test-only-secret",
        "admin.password=postgres-test-only",
        "notifications.outbox.enabled=false",
        "checkout.expiration.enabled=false", "sePay.bank.name=VCB",
        "sePay.bank.account=0000000001", "sePay.webhook.secret-key=staff-workspace-test-only"
})
@AutoConfigureMockMvc
@Transactional
@Import(PostgresTestConfiguration.class)
class UserProfileHttpIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    @Autowired EntityManager em;

    @Test
    void profileReloadKeepsConfirmedAvatarWhenAddressIsCleared() throws Exception {
        var user = new User();
        user.setEmail("profile-" + UUID.randomUUID() + "@example.test");
        user.setFullName("Profile");
        user.setStatus(UserStatus.ACTIVE);
        em.persist(user);
        var role = em.createQuery("select r from Role r where r.name='USER'", Role.class).getSingleResult();
        em.persist(new UserRole(user, role, null));
        var avatar = StoredFile.builder().ownerId(user.getId()).purpose(FilePurpose.USER_AVATAR)
                .status(FileStatus.AVAILABLE).objectKey("avatars/" + UUID.randomUUID())
                .originalFilename("avatar.png").contentType("image/png").expectedFileSize(100L).build();
        em.persist(avatar);
        em.flush();
        String token = "Bearer " + jwt.generateAccessToken(user);
        String view = "/api/v1/files/" + avatar.getId() + "/view";
        mvc.perform(put("/api/v1/users/me").header("Authorization", token).contentType("application/json")
                        .content("""
                                {"fullName":"Profile","avatarFileId":"%s","address":"  12 Nguyễn Huệ  "}
                                """.formatted(avatar.getId())))
                .andExpect(status().isOk());
        em.flush();
        em.clear();
        mvc.perform(get("/api/v1/users/me").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.avatarUrl").value(view))
                .andExpect(jsonPath("$.data.address").value("12 Nguyễn Huệ"));

        mvc.perform(put("/api/v1/users/me").header("Authorization", token).contentType("application/json")
                        .content("""
                                {"fullName":"Profile","address":""}
                                """))
                .andExpect(status().isOk());
        em.flush();
        em.clear();
        mvc.perform(get("/api/v1/users/me").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.avatarUrl").value(view))
                .andExpect(jsonPath("$.data.address").doesNotExist());
    }
}
