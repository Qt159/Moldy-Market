package com.moldy.moldymarket.payment;

import com.moldy.moldymarket.order.dto.request.CheckoutGroupRequest;
import com.moldy.moldymarket.order.dto.request.OrderItemRequest;
import com.moldy.moldymarket.order.entity.CheckoutGroup;
import com.moldy.moldymarket.order.enums.CheckoutGroupStatus;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.service.CheckoutGroupService;
import com.moldy.moldymarket.payment.entity.PaymentTransaction;
import com.moldy.moldymarket.payment.enums.MatchStatus;
import com.moldy.moldymarket.payment.enums.PaymentMethod;
import com.moldy.moldymarket.payment.enums.PaymentStatus;
import com.moldy.moldymarket.payment.enums.TransferType;
import com.moldy.moldymarket.payment.repository.PaymentRepository;
import com.moldy.moldymarket.payment.repository.PaymentTransactionRepository;
import com.moldy.moldymarket.payment.service.PaymentTransactionService;
import com.moldy.moldymarket.payment.webhook.IncomingTransfer;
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
import com.moldy.moldymarket.PostgresTestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Integration test for payment idempotency and concurrent callback processing.
 * Ensures that duplicate payment callbacks don't result in double-processing or data inconsistency.
 */
@SpringBootTest(properties = {
        "security.jwt.secret=postgres-integration-test-only-secret",
        "admin.password=postgres-test-only",
        "sePay.bank.name=VCB",
        "checkout.expiration.enabled=false",
        "sePay.webhook.secret-key=payment-idempotency-test-secret",
        "sePay.bank.account=test-account",
        "notifications.outbox.enabled=false"
})
@AutoConfigureMockMvc
@Import(PostgresTestConfiguration.class)
class PaymentIdempotencyIntegrationTest {

    @Autowired CheckoutGroupService checkoutService;
    @Autowired PaymentTransactionService paymentTransactionService;
    @Autowired PaymentRepository paymentRepository;
    @Autowired PaymentTransactionRepository paymentTransactionRepository;
    @Autowired PlatformTransactionManager transactionManager;
    @PersistenceContext EntityManager em;

    TransactionTemplate tx;
    UUID buyerId, sellerId;
    UUID productId, checkoutId;
    String buyerEmail;
    List<String> transferIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            // Create test users
            var buyer = createUser("buyer-" + UUID.randomUUID() + "@test.local");
            var seller = createUser("seller-" + UUID.randomUUID() + "@test.local");
            buyerId = buyer.getId();
            buyerEmail = buyer.getEmail();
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
        authenticate(buyerEmail, "USER");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        tx.executeWithoutResult(status -> {
            if (checkoutId != null) {
                em.createQuery("delete from OrderFunds f where f.orderId in (select o.id from Order o where o.checkoutGroup.id = :checkoutId)")
                        .setParameter("checkoutId", checkoutId).executeUpdate();
                em.createQuery("delete from Payment p where p.checkoutGroupId = :checkoutId")
                        .setParameter("checkoutId", checkoutId).executeUpdate();
                em.createQuery("delete from OrderItem i where i.order.checkoutGroup.id = :checkoutId")
                        .setParameter("checkoutId", checkoutId).executeUpdate();
                em.createQuery("delete from Order o where o.checkoutGroup.id = :checkoutId")
                        .setParameter("checkoutId", checkoutId).executeUpdate();
                em.createQuery("delete from CheckoutGroup c where c.id = :checkoutId")
                        .setParameter("checkoutId", checkoutId).executeUpdate();
            }
            if (!transferIds.isEmpty()) {
                em.createQuery("delete from PaymentTransaction p where p.provider = 'sepay' and p.externalId in :ids")
                        .setParameter("ids", transferIds).executeUpdate();
            }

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

    @Test
    void duplicatePaymentCallbacks_ShouldBeIdempotent() throws Exception {
        createCheckout(PaymentMethod.ONLINE_BANKING);
        var incomingTransfer = incoming("idempotency-test-");
        String externalId = incomingTransfer.externalId();

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch startLatch = new CountDownLatch(1);
            var first = executor.submit(() -> processAfterStart(startLatch, incomingTransfer));
            var second = executor.submit(() -> processAfterStart(startLatch, incomingTransfer));
            startLatch.countDown();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        } finally {
            executor.shutdownNow();
        }

        // Verify idempotency
        tx.executeWithoutResult(status -> {
            // Should have exactly one PaymentTransaction record
            var transactions = paymentTransactionRepository.findByExternalId(externalId);
            assertThat(transactions).hasSize(1);
            var transaction = transactions.get(0);
            assertThat(transaction.getMatchStatus())
                    .as("First transaction should be MATCHED")
                    .isEqualTo(MatchStatus.MATCHED);

            // Checkout should be in PAID state
            var group = em.find(CheckoutGroup.class, checkoutId);
            assertThat(group.getStatus())
                    .as("CheckoutGroup should be PAID after successful payment")
                    .isEqualTo(CheckoutGroupStatus.PAID);

            // Payment alone must not bypass seller confirmation.
            assertThat(group.getOrders()).isNotEmpty();
            group.getOrders().forEach(order ->
                    assertThat(order.getStatus())
                            .as("Paid order should wait for the seller")
                            .isEqualTo(OrderStatus.PENDING_CONFIRMED)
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
        createCheckout(PaymentMethod.ONLINE_BANKING);

        // Expire the checkout
        tx.executeWithoutResult(status ->
                em.createNativeQuery("UPDATE checkout_groups SET expired_at = :expiredAt WHERE id = :id")
                        .setParameter("expiredAt", Instant.now().minusSeconds(1))
                        .setParameter("id", checkoutId)
                        .executeUpdate()
        );

        paymentTransactionService.process(incoming("late-payment-"));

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

    @Test
    void paymentTransaction_ShouldHaveUniqueConstraintOnProviderAndExternalId() {
        String externalId = "unique-constraint-test-" + UUID.randomUUID();
        transferIds.add(externalId);

        tx.executeWithoutResult(status -> insertTransfer(externalId));

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> insertTransfer(externalId)))
                .isInstanceOf(ConstraintViolationException.class);
        assertThat(paymentTransactionRepository.findByExternalId(externalId)).hasSize(1);
    }

    private boolean processAfterStart(CountDownLatch startLatch, IncomingTransfer transfer) throws InterruptedException {
        startLatch.await();
        try {
            paymentTransactionService.process(transfer);
            return true;
        } catch (DataIntegrityViolationException e) {
            if (!paymentTransactionService.alreadyReceived(transfer.provider(), transfer.externalId())) {
                throw e;
            }
            return false;
        }
    }

    private void insertTransfer(String externalId) {
        em.persist(PaymentTransaction.builder()
                .provider("sepay")
                .externalId(externalId)
                .gateway("test-bank")
                .transactionDate(Instant.now())
                .accountNumber("test-account")
                .content("Test transfer")
                .transferType(TransferType.IN)
                .transferAmount(BigDecimal.valueOf(100))
                .build());
        em.flush();
    }

    private IncomingTransfer incoming(String prefix) {
        var payment = paymentRepository.findByCheckoutGroupId(checkoutId).orElseThrow();
        String externalId = prefix + UUID.randomUUID();
        transferIds.add(externalId);
        return new IncomingTransfer(
                "sepay", externalId, Instant.now(), "test-account", "test-bank",
                null, payment.getPaymentCode(), null, payment.getPaymentCode(),
                TransferType.IN, payment.getAmount(), null, "{}"
        );
    }

    private void createCheckout(PaymentMethod method) {
        var request = new CheckoutGroupRequest(
                List.of(new OrderItemRequest(productId, null)),
                "Test Checkout", "0901234567", "123 Test Street", method, null
        );
        checkoutId = checkoutService.createCheckoutGroup(request).id();
    }

    private User createUser(String email) {
        var user = new User();
        user.setEmail(email);
        user.setFullName("Test User");
        user.setStatus(UserStatus.ACTIVE);
        em.persist(user);
        return user;
    }

    private void authenticate(String email, String role) {
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        email,
                        "unused",
                        List.of(new SimpleGrantedAuthority("ROLE_" + role))
                ));
    }
}
