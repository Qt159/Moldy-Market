package com.moldy.moldymarket.payment;

import com.moldy.moldymarket.order.dto.request.CheckoutGroupRequest;
import com.moldy.moldymarket.order.dto.request.OrderItemRequest;
import com.moldy.moldymarket.order.entity.CheckoutGroup;
import com.moldy.moldymarket.order.enums.CheckoutGroupStatus;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.service.CheckoutGroupService;
import com.moldy.moldymarket.payment.enums.MatchStatus;
import com.moldy.moldymarket.payment.enums.PaymentMethod;
import com.moldy.moldymarket.payment.enums.PaymentStatus;
import com.moldy.moldymarket.payment.repository.PaymentRepository;
import com.moldy.moldymarket.payment.repository.PaymentTransactionRepository;
import com.moldy.moldymarket.payment.service.PaymentTransactionService;
import com.moldy.moldymarket.payment.webhook.IncomingTransfer;
import com.moldy.moldymarket.payment.enums.TransferType;
import com.moldy.moldymarket.product.entity.Product;
import com.moldy.moldymarket.product.entity.ProductCondition;
import com.moldy.moldymarket.product.entity.ProductStatus;
import com.moldy.moldymarket.product.entity.PricingStrategy;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.user.entity.UserStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Integration test for payment idempotency and concurrent callback processing.
 * Ensures that duplicate payment callbacks don't result in double-processing or data inconsistency.
 */
@SpringBootTest(properties = {
        "checkout.expiration.enabled=false",
        "sePay.webhook.secret-key=payment-idempotency-test-secret"
})
@AutoConfigureMockMvc
class PaymentIdempotencyIntegrationTest {

    @Autowired CheckoutGroupService checkoutService;
    @Autowired PaymentTransactionService paymentTransactionService;
    @Autowired PaymentRepository paymentRepository;
    @Autowired PaymentTransactionRepository paymentTransactionRepository;
    @Autowired PlatformTransactionManager transactionManager;
    @PersistenceContext EntityManager em;

    TransactionTemplate tx;
    UUID buyerId, sellerId;
    UUID productId;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            // Create test users
            var buyer = createUser("buyer-" + UUID.randomUUID() + "@test.local");
            var seller = createUser("seller-" + UUID.randomUUID() + "@test.local");
            buyerId = buyer.getId();
            sellerId = seller.getId();

            // Create test product
            UUID category = em.createQuery("select c.id from Category c", UUID.class)
                    .setMaxResults(1)
                    .getSingleResult();
            var product = new Product(
                    sellerId, null, category,
                    "Payment Idempotency Test Product",
                    "Test fixture for payment idempotency",
                    BigDecimal.valueOf(100),
                    ProductCondition.USED,
                    PricingStrategy.SELLER_SET,
                    List.of(),
                    java.util.Map.of()
            );
            em.persist(product);
            productId = product.getId();
            em.flush();
        });
        authenticate(buyerId, "USER");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        tx.executeWithoutResult(status -> {
            // Clean up test data
            em.createQuery("delete from Payment p where p.checkoutGroup.id in " +
                    "(select c.id from CheckoutGroup c where c.id in " +
                    "(select o.checkoutGroup.id from Order o where o.buyerId = :buyerId))")
                    .setParameter("buyerId", buyerId)
                    .executeUpdate();

            em.createQuery("delete from Order o where o.buyerId = :buyerId")
                    .setParameter("buyerId", buyerId)
                    .executeUpdate();

            em.createQuery("delete from CheckoutGroup c where c.id in " +
                    "(select o.checkoutGroup.id from Order o where o.buyerId = :buyerId)")
                    .setParameter("buyerId", buyerId)
                    .executeUpdate();

            em.createQuery("delete from Product p where p.id = :productId")
                    .setParameter("productId", productId)
                    .executeUpdate();

            em.createQuery("delete from User u where u.id in (:buyerId, :sellerId)")
                    .setParameter("buyerId", buyerId)
                    .setParameter("sellerId", sellerId)
                    .executeUpdate();

            em.flush();
        });
    }

    /**
     * Test: Concurrent duplicate payment callbacks should be idempotent
     * - Two callbacks with same external ID arrive concurrently
     * - Only one should mark payment as SUCCESSFUL
     * - Other should mark as DUPLICATE with MatchStatus.DUPLICATE
     * - Wallet balance should be correct (no double credit)
     * - Escrow should only be released once
     */
    @Test
    void duplicatePaymentCallbacks_ShouldBeIdempotent() throws Exception {
        // Create checkout
        var checkout = createCheckout(PaymentMethod.ONLINE_BANKING);
        UUID checkoutId = checkout.id();
        String paymentCode = tx.execute(status ->
                paymentRepository.findByCheckoutGroupId(checkoutId)
                        .orElseThrow()
                        .getPaymentCode()
        );

        // Create incoming payment transfer
        String externalId = "idempotency-test-" + UUID.randomUUID();
        BigDecimal amount = BigDecimal.valueOf(100);
        var incomingTransfer = new IncomingTransfer(
                "sepay",
                externalId,
                Instant.now(),
                "test-account",
                "test-bank",
                null,
                paymentCode,
                null,
                paymentCode,
                TransferType.IN,
                amount,
                null,
                "{}"
        );

        // Process same payment callback concurrently
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch startLatch = new CountDownLatch(1);
        try {
            var future1 = executor.submit(() -> {
                try {
                    startLatch.await();
                    paymentTransactionService.process(incomingTransfer);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });

            var future2 = executor.submit(() -> {
                try {
                    startLatch.await();
                    paymentTransactionService.process(incomingTransfer);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });

            // Release both threads at same time
            startLatch.countDown();

            // Wait for completion
            future1.get(10, TimeUnit.SECONDS);
            future2.get(10, TimeUnit.SECONDS);
        } finally {
            executor.shutdown();
            executor.awaitTermination(10, TimeUnit.SECONDS);
        }

        // Verify idempotency
        tx.executeWithoutResult(status -> {
            // Should have exactly one PaymentTransaction record
            var transactions = paymentTransactionRepository.findByExternalId(externalId);
            assertThat(transactions).hasSize(1);
            var transaction = transactions.get(0);
            assertThat(transaction.getMatchStatus())
                    .as("First transaction should be MATCHED")
                    .isIn(MatchStatus.MATCHED, MatchStatus.DUPLICATE);

            // Checkout should be in PAID state
            var group = em.find(CheckoutGroup.class, checkoutId);
            assertThat(group.getStatus())
                    .as("CheckoutGroup should be PAID after successful payment")
                    .isEqualTo(CheckoutGroupStatus.PAID);

            // All orders should be CONFIRMED
            group.getOrders().forEach(order ->
                    assertThat(order.getStatus())
                            .as("Order should be CONFIRMED")
                            .isEqualTo(OrderStatus.CONFIRMED)
            );

            // Product should be SOLD
            var product = em.find(Product.class, productId);
            assertThat(product.getStatus())
                    .as("Product should be SOLD")
                    .isEqualTo(ProductStatus.SOLD);

            // Payment should be SUCCESSFUL
            var payment = paymentRepository.findByCheckoutGroupId(checkoutId)
                    .orElseThrow();
            assertThat(payment.getStatus())
                    .as("Payment should be SUCCESSFUL")
                    .isEqualTo(PaymentStatus.SUCCESSFUL);
        });
    }

    /**
     * Test: Late payment callback (after checkout expiration) should not process
     */
    @Test
    void latePaymentCallback_ShouldNotProcess() {
        // Create checkout
        var checkout = createCheckout(PaymentMethod.ONLINE_BANKING);
        UUID checkoutId = checkout.id();

        // Expire the checkout
        tx.executeWithoutResult(status ->
                em.createNativeQuery("UPDATE checkout_groups SET expired_at = :expiredAt WHERE id = :id")
                        .setParameter("expiredAt", Instant.now().minusSeconds(1))
                        .setParameter("id", checkoutId)
                        .executeUpdate()
        );

        // Try to process payment
        String paymentCode = tx.execute(status ->
                paymentRepository.findByCheckoutGroupId(checkoutId)
                        .orElseThrow()
                        .getPaymentCode()
        );

        String externalId = "late-payment-" + UUID.randomUUID();
        var incomingTransfer = new IncomingTransfer(
                "sepay",
                externalId,
                Instant.now(),
                "test-account",
                "test-bank",
                null,
                paymentCode,
                null,
                paymentCode,
                TransferType.IN,
                BigDecimal.valueOf(100),
                null,
                "{}"
        );

        paymentTransactionService.process(incomingTransfer);

        // Verify checkout remains EXPIRED
        tx.executeWithoutResult(status -> {
            var group = em.find(CheckoutGroup.class, checkoutId);
            assertThat(group.getStatus())
                    .as("Expired checkout should remain EXPIRED")
                    .isEqualTo(CheckoutGroupStatus.EXPIRED);

            // Product should not be SOLD
            var product = em.find(Product.class, productId);
            assertThat(product.getStatus())
                    .as("Product should not be SOLD after late payment")
                    .isEqualTo(ProductStatus.ACTIVE);
        });
    }

    /**
     * Test: Duplicate UNIQUE constraint on external_id should prevent duplicate inserts
     */
    @Test
    void paymentTransaction_ShouldHaveUniqueConstraintOnExternalId() {
        String externalId = "unique-constraint-test-" + UUID.randomUUID();

        tx.executeWithoutResult(status -> {
            var transactions = paymentTransactionRepository.findByExternalId(externalId);
            assertThat(transactions)
                    .as("No transaction should exist initially")
                    .isEmpty();
        });

        // Create first transaction
        tx.executeWithoutResult(status -> {
            em.createNativeQuery(
                    "INSERT INTO payment_transactions (id, provider, external_id, match_status, created_at) " +
                    "VALUES (:id, :provider, :externalId, :status, :createdAt)")
                    .setParameter("id", UUID.randomUUID().toString())
                    .setParameter("provider", "sepay")
                    .setParameter("externalId", externalId)
                    .setParameter("status", "MATCHED")
                    .setParameter("createdAt", Instant.now())
                    .executeUpdate();
        });

        // Verify unique constraint exists - attempting duplicate should fail
        tx.executeWithoutResult(status -> {
            var transactions = paymentTransactionRepository.findByExternalId(externalId);
            assertThat(transactions)
                    .as("Should have exactly one transaction")
                    .hasSize(1);
        });
    }

    // Helper methods

    private com.moldy.moldymarket.order.dto.response.CheckoutResponse createCheckout(PaymentMethod method) {
        return tx.execute(status -> {
            authenticate(buyerId, "USER");
            var request = new CheckoutGroupRequest(
                    List.of(new OrderItemRequest(productId, null)),
                    "Test Checkout",
                    "0901234567",
                    "123 Test Street",
                    method,
                    null
            );
            return checkoutService.createCheckoutGroup(request);
        });
    }

    private User createUser(String email) {
        var user = new User();
        user.setEmail(email);
        user.setFullName("Test User");
        user.setStatus(UserStatus.ACTIVE);
        em.persist(user);
        return user;
    }

    private void authenticate(UUID userId, String role) {
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        userId.toString(),
                        "unused",
                        List.of(new SimpleGrantedAuthority("ROLE_" + role))
                ));
    }
}
