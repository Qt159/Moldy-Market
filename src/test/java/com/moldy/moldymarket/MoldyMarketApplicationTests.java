package com.moldy.moldymarket;

import com.moldy.moldymarket.category.entity.Category;
import com.moldy.moldymarket.category.entity.CategoryStatus;
import com.moldy.moldymarket.category.repository.CategoryRepository;
import com.moldy.moldymarket.review.entity.StoreReview;
import com.moldy.moldymarket.review.repository.StoreReviewRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "security.jwt.secret=application-integration-test-only-secret",
        "admin.password=application-test-only",
        "sePay.webhook.secret-key=application-test-only",
        "notifications.outbox.enabled=false"
})
@AutoConfigureMockMvc
@Import(PostgresTestConfiguration.class)
class MoldyMarketApplicationTests {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private CategoryRepository categories;

    @Autowired
    private StoreReviewRepository reviews;

    @Test
    void contextLoads() {
    }

    @Test
    void cookieAuthPreflightAcceptsOnlyConfiguredOrigins() throws Exception {
        mvc.perform(options("/api/v1/auth/refresh").header("Origin", "http://localhost:5174")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "X-Moldy-Auth"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5174"))
                .andExpect(header().string("Access-Control-Allow-Credentials", "true"));
        mvc.perform(options("/api/v1/auth/refresh").header("Origin", "https://unlisted.example.test")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden());
    }

    @Test
    @Transactional
    void publicStoreReviewsFilterAndPageWithoutChangingTheOverallRating() throws Exception {
        UUID storeId = UUID.randomUUID();
        reviews.saveAllAndFlush(List.of(
                review(storeId, 2, "Needs work", 1),
                review(storeId, 5, "Great", 2),
                review(storeId, 5, null, 3)));

        mvc.perform(get("/api/v1/reviews/stores/{id}", storeId)
                        .param("rating", "5").param("page", "2").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewCount").value(3))
                .andExpect(jsonPath("$.data.averageRating").value(4.0))
                .andExpect(jsonPath("$.data.countsByRating['5']").value(2))
                .andExpect(jsonPath("$.data.filteredCount").value(2))
                .andExpect(jsonPath("$.data.hasNext").value(false))
                .andExpect(jsonPath("$.data.reviews.length()").value(1))
                .andExpect(jsonPath("$.data.reviews[0].comment").value("Great"));
        mvc.perform(get("/api/v1/reviews/stores/{id}", storeId).param("withComment", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.commentCount").value(2))
                .andExpect(jsonPath("$.data.reviews.length()").value(2));
        mvc.perform(get("/api/v1/reviews/stores/{id}", storeId).param("rating", "6"))
                .andExpect(status().isBadRequest());
    }

    private StoreReview review(UUID storeId, int rating, String comment, int timestamp) {
        return StoreReview.builder().storeId(storeId).buyerId(UUID.randomUUID()).buyerName("Test buyer")
                .sellerId(UUID.randomUUID()).orderId(UUID.randomUUID()).rating(rating).comment(comment)
                .createdAt(Instant.ofEpochSecond(timestamp)).build();
    }

    @Test
    void frontendCanLoadTheCategoryTreeAndDetailAndFilterProducts() throws Exception {
        Category root = categories.findAllByStatusOrderByLevelAscNameAsc(CategoryStatus.ACTIVE).stream()
                .filter(Category::isRoot)
                .findFirst()
                .orElseThrow();
        String categoryId = root.getId().toString();

        mvc.perform(get("/api/v1/categories"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].children").isArray());

        mvc.perform(get("/api/v1/categories/{id}", categoryId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(categoryId))
                .andExpect(jsonPath("$.data.hasChildren").value(true));

        mvc.perform(get("/api/v1/products/search")
                        .param("categoryId", categoryId)
                        .param("page", "1")
                        .param("size", "8"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.items").isArray());
    }
}
