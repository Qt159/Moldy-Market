package com.moldy.moldymarket.order.controller;

import com.moldy.moldymarket.order.entity.CheckoutGroup;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.entity.OrderItem;
import com.moldy.moldymarket.order.enums.CheckoutGroupStatus;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.payment.entity.Payment;
import com.moldy.moldymarket.payment.enums.PaymentMethod;
import com.moldy.moldymarket.role.entity.Role;
import com.moldy.moldymarket.security.jwt.JwtService;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.user.entity.UserStatus;
import com.moldy.moldymarket.userrole.entity.UserRole;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "checkout.expiration.enabled=false",
        "security.jwt.secret=admin-order-integration-test-secret",
        "admin.password=admin-order-integration-test-only",
        "notifications.outbox.enabled=false"
})
@AutoConfigureMockMvc
@Transactional
@Testcontainers
@DirtiesContext
class AdminOrderHttpIntegrationTest {

    private static final String PATH = "/api/v1/admin/orders";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "create");
    }

    @Autowired MockMvc mvc;
    @Autowired JwtService jwt;
    @PersistenceContext EntityManager em;

    private User admin;
    private User buyer;

    @BeforeEach
    void createActors() {
        admin = createUser("ADMIN");
        buyer = createUser("USER");
        em.flush();
    }

    @Test
    void rejectsAnonymousRequests() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH + "/{orderId}", UUID.randomUUID())).andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsNonAdminUsers() throws Exception {
        mvc.perform(get(PATH).header("Authorization", bearer(buyer)))
                .andExpect(status().isForbidden());

        var order = createOrder("ORD0000001", buyer, OrderStatus.CONFIRMED, Instant.now());
        mvc.perform(get(PATH + "/{orderId}", order.getId()).header("Authorization", bearer(buyer)))
                .andExpect(status().isForbidden());
    }

    @Test
    void listsOrdersAcrossBuyersWithStablePaginationAndSummaryFields() throws Exception {
        Instant createdAt = Instant.parse("2026-11-29T10:00:00Z");
        Order first = createOrder("ORD0000001", buyer, OrderStatus.CONFIRMED, createdAt);
        Order second = createOrder("ORD0000002", createUser("USER"), OrderStatus.SHIPPING, createdAt);
        List<Order> sorted = List.of(first, second).stream()
                .sorted(Comparator.comparing((Order order) -> order.getId().toString()).reversed())
                .toList();

        mvc.perform(get(PATH).header("Authorization", bearer(admin)).param("page", "1").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.size").value(1))
                .andExpect(jsonPath("$.data.hasNext").value(true))
                .andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.content.length()").value(1))
                .andExpect(jsonPath("$.data.content[0].id").value(sorted.get(0).getId().toString()))
                .andExpect(jsonPath("$.data.content[0].orderCode").value(sorted.get(0).getOrderCode()))
                .andExpect(jsonPath("$.data.content[0].totalAmount").value(100_000))
                .andExpect(jsonPath("$.data.content[0].createdAt").value(createdAt.toString()))
                .andExpect(jsonPath("$.data.content[0].receiverName").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.content[0].receiverPhone").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.content[0].shippingAddress").doesNotHaveJsonPath());

        mvc.perform(get(PATH).header("Authorization", bearer(admin)).param("page", "2").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(2))
                .andExpect(jsonPath("$.data.hasNext").value(false))
                .andExpect(jsonPath("$.data.content[0].id").value(sorted.get(1).getId().toString()));
    }

    @Test
    void filtersByOrderStatus() throws Exception {
        Instant createdAt = Instant.parse("2026-11-29T10:00:00Z");
        createOrder("ORD0000001", buyer, OrderStatus.CONFIRMED, createdAt);
        Order shipping = createOrder("ORD0000002", buyer, OrderStatus.SHIPPING, createdAt);

        mvc.perform(get(PATH).header("Authorization", bearer(admin)).param("status", "SHIPPING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.size").value(20))
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].id").value(shipping.getId().toString()))
                .andExpect(jsonPath("$.data.content[0].status").value("SHIPPING"));
    }

    @Test
    void returnsAnEmptyPageAndCapsPageSize() throws Exception {
        mvc.perform(get(PATH).header("Authorization", bearer(admin)).param("size", "101"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.size").value(100))
                .andExpect(jsonPath("$.data.content").isEmpty())
                .andExpect(jsonPath("$.data.totalElements").value(0))
                .andExpect(jsonPath("$.data.hasNext").value(false));
    }

    @Test
    void returnsOrderNotFoundWhenAnAdminOpensAnUnknownId() throws Exception {
        mvc.perform(get(PATH + "/{orderId}", UUID.randomUUID()).header("Authorization", bearer(admin)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_EXISTED"));
    }

    @Test
    void returnsAnOrderWithoutInventingPaymentDataForLegacyOrders() throws Exception {
        var order = createOrder("ORD0000001", buyer, OrderStatus.CONFIRMED, Instant.now());

        mvc.perform(get(PATH + "/{orderId}", order.getId()).header("Authorization", bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(order.getId().toString()))
                .andExpect(jsonPath("$.data.paymentMethod").isEmpty())
                .andExpect(jsonPath("$.data.paymentStatus").isEmpty())
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.items").isEmpty());
    }

    @Test
    void returnsItemsAndMilestonesWithPerOrderCodStatusForASharedPayment() throws Exception {
        Instant createdAt = Instant.parse("2026-11-29T10:00:00Z");
        Instant deliveredAt = createdAt.plusSeconds(3600);
        var checkout = CheckoutGroup.builder()
                .buyerId(buyer.getId())
                .totalAmount(BigDecimal.valueOf(200_000))
                .build();
        checkout.setStatus(CheckoutGroupStatus.PAY_ON_DELIVERY);
        em.persist(checkout);
        em.persist(Payment.builder().checkoutGroupId(checkout.getId()).payerId(buyer.getId())
                .amount(BigDecimal.valueOf(200_000)).method(PaymentMethod.COD).build());

        var paid = createOrder("ORD0000001", buyer, OrderStatus.COMPLETED, createdAt, checkout);
        var pending = createOrder("ORD0000002", buyer, OrderStatus.DELIVERED, createdAt, checkout);
        paid.setConfirmedAt(createdAt.plusSeconds(300));
        paid.setShippedAt(createdAt.plusSeconds(900));
        paid.setDeliveredAt(deliveredAt);
        paid.setPaidAt(deliveredAt);
        paid.setCompletedAt(deliveredAt);
        paid.addOrderItem(OrderItem.builder().productId(UUID.randomUUID())
                .productName("Fixture camera").unitPrice(BigDecimal.valueOf(50_000)).quantity(2).build());
        em.flush();
        em.clear();

        mvc.perform(get(PATH + "/{orderId}", paid.getId()).header("Authorization", bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.orderCode").value("ORD0000001"))
                .andExpect(jsonPath("$.data.status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.totalAmount").value(100_000))
                .andExpect(jsonPath("$.data.paymentMethod").value("COD"))
                .andExpect(jsonPath("$.data.paymentStatus").value("SUCCESSFUL"))
                .andExpect(jsonPath("$.data.createdAt").value(createdAt.toString()))
                .andExpect(jsonPath("$.data.confirmedAt").value(createdAt.plusSeconds(300).toString()))
                .andExpect(jsonPath("$.data.shippedAt").value(createdAt.plusSeconds(900).toString()))
                .andExpect(jsonPath("$.data.deliveredAt").value(deliveredAt.toString()))
                .andExpect(jsonPath("$.data.paidAt").value(deliveredAt.toString()))
                .andExpect(jsonPath("$.data.completedAt").value(deliveredAt.toString()))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].id").isNumber())
                .andExpect(jsonPath("$.data.items[0].productName").value("Fixture camera"))
                .andExpect(jsonPath("$.data.items[0].unitPrice").value(50_000))
                .andExpect(jsonPath("$.data.items[0].quantity").value(2))
                .andExpect(jsonPath("$.data.receiverName").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.receiverPhone").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.data.shippingAddress").doesNotHaveJsonPath());

        mvc.perform(get(PATH + "/{orderId}", pending.getId()).header("Authorization", bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.paymentMethod").value("COD"))
                .andExpect(jsonPath("$.data.paymentStatus").value("PENDING"))
                .andExpect(jsonPath("$.data.paidAt").isEmpty());
    }

    private User createUser(String roleName) {
        var user = new User();
        user.setEmail(UUID.randomUUID() + "@example.test");
        user.setFullName("Order test user");
        user.setStatus(UserStatus.ACTIVE);
        em.persist(user);

        var role = em.createQuery("select r from Role r where r.name = :name", Role.class)
                .setParameter("name", roleName)
                .getSingleResult();
        em.persist(new UserRole(user, role, null));
        return user;
    }

    private Order createOrder(String code, User orderBuyer, OrderStatus orderStatus, Instant createdAt) {
        return createOrder(code, orderBuyer, orderStatus, createdAt, null);
    }

    private Order createOrder(String code, User orderBuyer, OrderStatus orderStatus, Instant createdAt,
                              CheckoutGroup checkout) {
        var order = Order.builder()
                .orderCode(code)
                .buyerId(orderBuyer.getId())
                .sellerId(buyer.getId())
                .status(orderStatus)
                .checkoutGroup(checkout)
                .receiverName("Test buyer")
                .receiverPhone("0900000000")
                .shippingAddress("Test address")
                .shippingFee(BigDecimal.ZERO)
                .totalAmount(BigDecimal.valueOf(100_000))
                .build();
        em.persist(order);
        em.flush();
        em.createNativeQuery("update orders set created_at = :stamp where id = :id")
                .setParameter("stamp", createdAt)
                .setParameter("id", order.getId())
                .executeUpdate();
        return order;
    }

    private String bearer(User user) {
        return "Bearer " + jwt.generateAccessToken(user);
    }
}
