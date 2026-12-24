package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.payment.enums.MatchStatus;
import com.moldy.moldymarket.voucher.model.DiscountType;
import com.moldy.moldymarket.voucher.model.Voucher;
import com.moldy.moldymarket.cart.entity.Cart;
import com.moldy.moldymarket.cart.entity.CartItem;
import com.moldy.moldymarket.cart.service.CartService;
import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.dispute.dto.request.DisputeCreationRequest;
import com.moldy.moldymarket.dispute.dto.request.ReviewDisputeRequest;
import com.moldy.moldymarket.dispute.enums.DisputeDecision;
import com.moldy.moldymarket.dispute.enums.DisputeReason;
import com.moldy.moldymarket.dispute.enums.DisputeStatus;
import com.moldy.moldymarket.dispute.repository.DisputeRepository;
import com.moldy.moldymarket.dispute.service.DisputeService;
import com.moldy.moldymarket.order.dto.request.*;
import com.moldy.moldymarket.order.dto.response.CheckoutResponse;
import com.moldy.moldymarket.order.entity.CheckoutGroup;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.entity.OrderFunds;
import com.moldy.moldymarket.order.enums.*;
import com.moldy.moldymarket.order.repository.OrderFundsRepository;
import com.moldy.moldymarket.payment.enums.*;
import com.moldy.moldymarket.payment.repository.PaymentRepository;
import com.moldy.moldymarket.payment.service.AdminPaymentTransactionService;
import com.moldy.moldymarket.payment.service.PaymentTransactionService;
import com.moldy.moldymarket.payment.webhook.IncomingTransfer;
import com.moldy.moldymarket.product.entity.*;
import com.moldy.moldymarket.user.entity.*;
import com.moldy.moldymarket.wallet.repository.WalletRepository;
import com.moldy.moldymarket.wallet.repository.WalletTransactionRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "checkout.expiration.enabled=false",
        "order-funds.settlement.enabled=false",
        "order.completion.enabled=false",
        "sePay.webhook.secret-key=checkout-integration-test-secret",
        "sePay.bank.account=test-account",
        "security.jwt.secret=checkout-settlement-integration-test-only",
        "admin.password=checkout-settlement-integration-test-only",
        "notifications.outbox.enabled=false",
        "app.rate-limit.store=memory"
})
@AutoConfigureMockMvc
@Testcontainers
@DirtiesContext
class CheckoutPaymentIntegrationTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "create");
    }

    @BeforeAll
    static void migrateOrderFunds(@Autowired JdbcTemplate jdbc) throws Exception {
        jdbc.execute(Files.readString(Path.of("deploy/sql/20261206-order-funds.sql")));
        jdbc.execute(Files.readString(Path.of("deploy/sql/20261206-voucher-redemptions.sql")));
        jdbc.execute(Files.readString(Path.of("deploy/sql/20261206-withdrawal-hardening.sql")));
        jdbc.execute(Files.readString(Path.of("deploy/sql/20261206-product-description-size.sql")));
        jdbc.execute(Files.readString(Path.of("deploy/sql/20261207-timed-account-locks.sql")));
    }

    @Autowired CheckoutGroupService checkoutService;
    @Autowired PaymentTransactionService transferService;
    @Autowired AdminPaymentTransactionService reconciliation;
    @Autowired PaymentRepository payments;
    @Autowired OrderService orders;
    @Autowired OrderFundsService fundsService;
    @Autowired OrderFundsRepository fundsRepository;
    @Autowired DisputeService disputes;
    @Autowired DisputeRepository disputeRepository;
    @Autowired WalletRepository wallets;
    @Autowired WalletTransactionRepository walletTransactions;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired MockMvc mvc;
    @MockitoSpyBean CartService carts;
    @PersistenceContext EntityManager em;
    TransactionTemplate tx;
    List<UUID> userIds=new ArrayList<>(), productIds=new ArrayList<>();
    List<UUID> checkoutIds=new CopyOnWriteArrayList<>();
    List<String> externalIds=new ArrayList<>();
    List<UUID> voucherIds=new ArrayList<>();
    UUID buyerId, sellerId, otherSellerId;
    String buyerEmail, sellerEmail, otherSellerEmail;

    @BeforeEach void fixtures() {
        tx=new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status->{
            var buyer=user(); var seller=user(); var otherSeller=user();
            buyerId=buyer.getId(); buyerEmail=buyer.getEmail();
            sellerId=seller.getId(); sellerEmail=seller.getEmail();
            otherSellerId=otherSeller.getId(); otherSellerEmail=otherSeller.getEmail();
            UUID category=em.createQuery("select c.id from Category c",UUID.class).setMaxResults(1).getSingleResult();
            for(int i=0;i<3;i++) {
                var product=new Product(i==1?otherSellerId:sellerId,null,category,"Checkout test","Test fixture",
                        BigDecimal.valueOf((i+1)*10),ProductCondition.USED,PricingStrategy.SELLER_SET,List.of(),Map.of());
                em.persist(product); productIds.add(product.getId());
            }
            var cart=Cart.builder().user(buyer).build();
            for(int i=0;i<3;i++) cart.addItem(CartItem.builder().listingId(productIds.get(i))
                    .sellerId(i==1?otherSellerId:sellerId).priceAtAddTime(BigDecimal.valueOf((i+1)*10))
                    .totalPrice(BigDecimal.valueOf((i+1)*10)).build());
            em.persist(cart); em.flush();
        });
        authenticate(buyerEmail,"USER");
    }

    @AfterEach void cleanup() {
        reset(carts);
        SecurityContextHolder.clearContext();
        tx.executeWithoutResult(status->{
            if(!checkoutIds.isEmpty()) {
                for (UUID checkoutId : checkoutIds) {
                    em.createNativeQuery(
                                    "DELETE FROM voucher_redemptions WHERE checkout_id = ?1"
                            )
                            .setParameter(1, checkoutId)
                            .executeUpdate();
                }
                delete("delete from DisputeRequest d where d.orderId in (select o.id from Order o where o.checkoutGroup.id in :ids)", checkoutIds);
                delete("delete from OrderFunds f where f.orderId in (select o.id from Order o where o.checkoutGroup.id in :ids)", checkoutIds);
                delete("delete from Payment p where p.checkoutGroupId in :ids",checkoutIds);
                delete("delete from OrderItem i where i.order.checkoutGroup.id in :ids",checkoutIds);
                delete("delete from Order o where o.checkoutGroup.id in :ids",checkoutIds);
                delete("delete from CheckoutGroup c where c.id in :ids",checkoutIds);
            }
            if(!externalIds.isEmpty()) delete("delete from PaymentTransaction p where lower(p.provider)='sepay' and p.externalId in :ids",externalIds);
            if(!voucherIds.isEmpty()) delete("delete from Voucher v where v.id in :ids",voucherIds);
            if(!userIds.isEmpty()) {
                delete("delete from WalletTransaction t where t.walletId in (select w.id from Wallet w where w.userId in :ids)", userIds);
                delete("delete from Wallet w where w.userId in :ids", userIds);
                delete("delete from CartItem i where i.cart.user.id in :ids",userIds);
                delete("delete from Cart c where c.user.id in :ids",userIds);
            }
            if(!productIds.isEmpty()) delete("delete from Product p where p.id in :ids",productIds);
            if(!userIds.isEmpty()) delete("delete from User u where u.id in :ids",userIds);
        });
    }

    @Test void  onlinePaymentWaitsForBothSellersAndKeepsUnselectedCartItems() {
        var checkout=create(PaymentMethod.ONLINE_BANKING,productIds.subList(0,2));
        assertThat(checkout.orders()).hasSize(2);
        assertThat(checkout.paymentResponse().paymentStatus()).isEqualTo("PENDING");
        assertThat(checkout.paymentResponse().method()).isEqualTo(PaymentMethod.ONLINE_BANKING);
        assertThat(checkout.orders()).allMatch(order->checkout.id().equals(order.checkoutGroupId()));
        var incoming=incoming(checkout.id());
        transferService.process(incoming);
        assertPaid(checkout.id());
        transferService.process(incoming(checkout.id()));
        tx.executeWithoutResult(status->{
            assertThat(checkout.orders()).allSatisfy(order -> {
                var funds = fundsRepository.findById(order.id()).orElseThrow();
                assertThat(funds.getState()).isEqualTo(OrderFunds.State.HELD);
                assertThat(funds.getBuyerPaidAmount()).isEqualByComparingTo(order.totalAmount());
            });
            assertThat(cartProducts()).containsExactly(productIds.get(2));
            assertThat(em.createQuery("select p.matchStatus from PaymentTransaction p where p.externalId=:id",MatchStatus.class)
                    .setParameter("id",externalIds.get(1)).getSingleResult()).isEqualTo(MatchStatus.DUPLICATE);
        });
    }

    @Test void failingCartWriteRollsBackReceiptPaymentOrdersAndProductsAndCanRetry() {
        var checkout=create(PaymentMethod.ONLINE_BANKING,productIds.subList(0,2));
        var incoming=incoming(checkout.id());
        doThrow(new IllegalStateException("Injected cart failure")).when(carts).removePurchasedItems(any(UUID.class),anyCollection());
        assertThatThrownBy(()->transferService.process(incoming)).isInstanceOf(RuntimeException.class);
        reset(carts);
        tx.executeWithoutResult(status->{
            var group=em.find(CheckoutGroup.class,checkout.id());
            assertThat(group.getStatus()).isEqualTo(CheckoutGroupStatus.PENDING_PAYMENT);
            assertThat(group.getOrders()).allMatch(order->order.getStatus()==OrderStatus.PENDING_PAYMENT);
            assertThat(group.getOrders()).noneMatch(order -> fundsRepository.existsById(order.getId()));
            assertThat(payments.findByCheckoutGroupId(checkout.id()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.PENDING);
            assertThat(cartProducts()).containsExactlyInAnyOrderElementsOf(productIds);
            assertThat(em.find(Product.class,productIds.get(0)).getStatus()).isEqualTo(ProductStatus.ACTIVE);
            assertThat(em.createQuery("select count(p) from PaymentTransaction p where p.externalId=:id",Long.class)
                    .setParameter("id",incoming.externalId()).getSingleResult()).isZero();
        });
        transferService.process(incoming);
        assertPaid(checkout.id());
    }

    @Test void recordingTransferToAnotherBankAccountDoesNotPayCheckout() {
        var checkout = create(PaymentMethod.ONLINE_BANKING, productIds.subList(0, 2));
        var valid = incoming(checkout.id());
        transferService.process(new IncomingTransfer(valid.provider(), valid.externalId(),
                valid.transactionTime(), "different-account", valid.gateway(), valid.subAccount(),
                valid.content(), valid.description(), valid.paymentCode(), valid.type(),
                valid.amount(), valid.referenceCode(), valid.rawPayload()));

        tx.executeWithoutResult(status -> {
            assertThat(em.find(CheckoutGroup.class, checkout.id()).getStatus())
                    .isEqualTo(CheckoutGroupStatus.PENDING_PAYMENT);
            assertThat(em.createQuery("select t.matchStatus from PaymentTransaction t where t.externalId=:id",
                    MatchStatus.class).setParameter("id", valid.externalId()).getSingleResult())
                    .isEqualTo(MatchStatus.ACCOUNT_MISMATCH);
        });
        authenticate(buyerEmail, "ADMIN");
        var pending = reconciliation.listTransactions(MatchStatus.ACCOUNT_MISMATCH, true,
                org.springframework.data.domain.PageRequest.of(0, 20));
        assertThat(pending.content()).extracting(row -> row.externalId()).contains(valid.externalId());
    }

    @Test void contentOnlyTransferCanBeReconciledOnceAndLeavesTheQueue() {
        var checkout = create(PaymentMethod.ONLINE_BANKING, List.of(productIds.get(0)));
        var valid = incoming(checkout.id());
        transferService.process(new IncomingTransfer(valid.provider(), valid.externalId(),
                valid.transactionTime(), valid.accountNumber(), valid.gateway(), null,
                "Transfer " + valid.paymentCode(), null, null, TransferType.IN, BigDecimal.ONE, null, "{}"));
        authenticate(otherSellerEmail, "ADMIN");
        var page = org.springframework.data.domain.PageRequest.of(0, 20);
        var row = reconciliation.listTransactions(null, true, page).content().stream()
                .filter(t -> t.externalId().equals(valid.externalId())).findFirst().orElseThrow();
        assertThat(row.payerId()).isEqualTo(buyerId);
        assertThat(row.matchStatus()).isEqualTo(MatchStatus.AMOUNT_MISMATCH);
        reconciliation.refundToBuyerWallet(row.id(), null);
        assertThatThrownBy(() -> reconciliation.refundToBuyerWallet(row.id(), null))
                .isInstanceOf(AppException.class).hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_PAYMENT_STATE);
        assertThat(balance(buyerId)).isEqualByComparingTo("1");
        assertThat(reconciliation.listTransactions(null, true, page).content())
                .noneMatch(t -> t.id().equals(row.id()));
    }

    @Test void simultaneousAdminCancellationsOfPaidPendingOrderRefundOnlyOnce() throws Exception {
        var checkout = create(PaymentMethod.ONLINE_BANKING, List.of(productIds.get(0)));
        UUID orderId = checkout.orders().get(0).id();
        transferService.process(incoming(checkout.id()));
        tx.executeWithoutResult(status -> em.find(User.class, sellerId)
                .lock(otherSellerId, "Permanent lock", Instant.now()));
        var start = new CountDownLatch(1);
        Callable<Boolean> cancel = () -> {
            authenticate(otherSellerEmail, "ADMIN");
            try {
                start.await();
                orders.cancelOrderByAdmin(orderId, "Seller permanently locked");
                return true;
            } catch (AppException e) {
                assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_ORDER_STATE);
                return false;
            } finally {
                SecurityContextHolder.clearContext();
            }
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(cancel);
            var second = pool.submit(cancel);
            start.countDown();
            assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        } finally {
            pool.shutdownNow();
        }
        assertThat(balance(buyerId)).isEqualByComparingTo("10");
        assertThat(walletTransactions.existsByIdempotencyKey("admin-order-refund:" + orderId)).isTrue();
        assertThat(fundsRepository.findById(orderId).orElseThrow().getState()).isEqualTo(OrderFunds.State.REFUNDED);
        tx.executeWithoutResult(status -> {
            Order refunded = em.find(Order.class, orderId);
            assertThat(refunded.getStatus()).isEqualTo(OrderStatus.REFUNDED);
            assertThat(refunded.getCancelReason()).isEqualTo("Seller permanently locked");
            assertThat(em.find(Product.class, productIds.get(0)).getStatus()).isEqualTo(ProductStatus.ACTIVE);
            assertThat(payments.findByCheckoutGroupId(checkout.id()).orElseThrow().getStatus())
                    .isEqualTo(PaymentStatus.SUCCESSFUL);
        });
    }

    @Test void voucherCannotBeReservedForTwoCheckoutsByTheSameBuyer() {
        String code = tx.execute(status -> {
            Voucher voucher = new Voucher();
            voucher.setCode("TEST-" + UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT));
            voucher.setDiscountType(DiscountType.FIXED);
            voucher.setDiscountValue(BigDecimal.ONE);
            voucher.setRemainingQuantity(3);
            voucher.setExpiredAt(Instant.now().plusSeconds(3600));
            em.persist(voucher);
            voucherIds.add(voucher.getId());
            return voucher.getCode();
        });
        create(PaymentMethod.ONLINE_BANKING, List.of(productIds.get(0)), code);

        assertThatThrownBy(() -> create(PaymentMethod.ONLINE_BANKING, List.of(productIds.get(1)), code))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.VOUCHER_ALREADY_USED);
        tx.executeWithoutResult(status -> {
            Voucher voucher = em.find(Voucher.class, voucherIds.get(0));
            assertThat(voucher.getReservedQuantity()).isEqualTo(1);
            assertThat(voucher.getRemainingQuantity()).isEqualTo(2);
        });
    }

    @Test void lateMoneyIsRetainedForReconciliationWithoutSellingOrRemovingCart() {
        var checkout=create(PaymentMethod.ONLINE_BANKING,List.of(productIds.get(0)));
        tx.executeWithoutResult(status -> {
            int updated = em.createNativeQuery("""
            UPDATE checkout_groups
            SET expired_at = ?1
            WHERE id = ?2
            """)
                    .setParameter(1, Instant.now().minusSeconds(1))
                    .setParameter(2, checkout.id())
                    .executeUpdate();

            assertThat(updated).isEqualTo(1);
        });
        var incoming=incoming(checkout.id()); transferService.process(incoming);
        tx.executeWithoutResult(status->{
            assertThat(em.find(CheckoutGroup.class,checkout.id()).getStatus()).isEqualTo(CheckoutGroupStatus.EXPIRED);
            var product=em.find(Product.class,productIds.get(0));
            assertThat(product.getStatus()).isEqualTo(ProductStatus.ACTIVE);
            assertThat(product.getReservedCheckoutId()).isNull();
            assertThat(cartProducts()).hasSize(3);
            assertThat(em.createQuery("select p.matchStatus from PaymentTransaction p where p.externalId=:id",MatchStatus.class)
                    .setParameter("id",incoming.externalId()).getSingleResult()).isEqualTo(MatchStatus.LATE);
        });
    }

    @Test void codMovesThroughOwnerConfirmationAdminDeliveryAndCollection() {
        var checkout=create(PaymentMethod.COD,List.of(productIds.get(0)));
        UUID orderId=checkout.orders().get(0).id();
        assertThat(checkout.status()).isEqualTo(CheckoutGroupStatus.PAY_ON_DELIVERY);
        assertThat(checkout.paymentResponse().method()).isEqualTo(PaymentMethod.COD);
        authenticate(sellerEmail,"USER"); orders.confirmOrder(orderId);
        assertThatThrownBy(()->orders.startShipping(orderId)).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        authenticate(buyerEmail,"ADMIN"); orders.startShipping(orderId); orders.markDelivered(orderId); orders.receivedCOD(orderId);
        orders.receivedCOD(orderId);
        assertThat(orderStatus(orderId)).isEqualTo(OrderStatus.DELIVERED);
        tx.executeWithoutResult(status->{
            assertThat(fundsRepository.findById(orderId).orElseThrow().getState()).isEqualTo(OrderFunds.State.HELD);
            assertThat(payments.findByCheckoutGroupId(checkout.id()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.SUCCESSFUL);
            assertThat(em.find(CheckoutGroup.class,checkout.id()).getStatus()).isEqualTo(CheckoutGroupStatus.PAID);
            assertThat(cartProducts()).containsExactlyInAnyOrder(productIds.get(1),productIds.get(2));
        });
    }

    @Test
    void automaticallyCompletesOnlyThePaidCodOrderAfterBothMilestonesAreOldEnough() {
        var checkout = create(PaymentMethod.COD, productIds.subList(0, 2));
        UUID collectedId = checkout.orders().stream().filter(order -> sellerId.equals(order.sellerId()))
                .findFirst().orElseThrow().id();
        UUID unpaidId = checkout.orders().stream().filter(order -> !collectedId.equals(order.id()))
                .findFirst().orElseThrow().id();
        authenticate(sellerEmail, "USER");
        orders.confirmOrder(collectedId);
        authenticate(otherSellerEmail, "USER");
        orders.confirmOrder(unpaidId);
        authenticate(buyerEmail, "ADMIN");
        for (UUID id : List.of(collectedId, unpaidId)) {
            orders.startShipping(id);
            orders.markDelivered(id);
        }
        orders.receivedCOD(collectedId);
        var now = Instant.now();
        tx.executeWithoutResult(status -> {
            for (UUID id : List.of(collectedId, unpaidId)) {
                em.find(Order.class, id).setDeliveredAt(now.minus(74, ChronoUnit.HOURS));
            }
        });

        orders.autoCompleteDeliveredOrder(collectedId, now);
        assertThat(orderStatus(collectedId)).isEqualTo(OrderStatus.DELIVERED);
        assertThat(orders.findOrdersDueForAutomaticCompletion(now)).doesNotContain(collectedId, unpaidId);

        tx.executeWithoutResult(status ->
                em.find(Order.class, collectedId).setPaidAt(now.minus(72, ChronoUnit.HOURS).minusSeconds(1)));
        assertThat(orders.findOrdersDueForAutomaticCompletion(now)).contains(collectedId).doesNotContain(unpaidId);
        orders.autoCompleteDeliveredOrder(collectedId, now);
        orders.autoCompleteDeliveredOrder(unpaidId, now);
        orders.autoCompleteDeliveredOrder(collectedId, now);

        assertThat(orderStatus(collectedId)).isEqualTo(OrderStatus.COMPLETED);
        assertThat(orderStatus(unpaidId)).isEqualTo(OrderStatus.DELIVERED);
        tx.executeWithoutResult(status -> {
            var completed = em.find(Order.class, collectedId);
            assertThat(completed.getReturnDeadline()).isEqualTo(completed.getCompletedAt().plus(7, ChronoUnit.DAYS));
            assertThat(em.find(Order.class, unpaidId).getReturnDeadline()).isNull();
            assertThat(payments.findByCheckoutGroupId(checkout.id()).orElseThrow().getStatus())
                    .isEqualTo(PaymentStatus.PENDING);
        });
        assertThat(fundsRepository.findById(collectedId).orElseThrow().getState()).isEqualTo(OrderFunds.State.HELD);
        assertThat(balance(sellerId)).isZero();
    }

    @Test
    void paysSellerOnceOnlyAfterReturnDeadline() {
        UUID orderId = completePaidOnlineOrder();
        fundsService.releaseIfDue(orderId, Instant.now());
        assertThat(balance(sellerId)).isZero();
        expireDisputeWindow(orderId);
        assertThat(fundsRepository.findDueOrderIds(
                OrderStatus.COMPLETED, OrderFunds.State.HELD, Instant.now())).contains(orderId);

        fundsService.releaseIfDue(orderId, Instant.now());
        fundsService.releaseIfDue(orderId, Instant.now());

        assertThat(balance(sellerId)).isEqualByComparingTo("10");
        assertThat(balance(buyerId)).isZero();
        assertThat(fundsRepository.findById(orderId).orElseThrow().getState()).isEqualTo(OrderFunds.State.CAPTURED);
    }

    @Test
    void refundsBuyerOnceWhileReleaseJobRuns() throws Exception {
        UUID orderId = completePaidOnlineOrder();
        UUID disputeId = openDispute(orderId);
        expireDisputeWindow(orderId);
        var executor = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            var release = executor.submit(() -> {
                start.await();
                fundsService.releaseIfDue(orderId, Instant.now());
                return null;
            });
            var refund = executor.submit(() -> {
                start.await();
                approveDispute(disputeId);
                return null;
            });
            start.countDown();
            release.get(15, TimeUnit.SECONDS);
            refund.get(15, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
        assertThatThrownBy(() -> approveDispute(disputeId)).isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.DISPUTE_INVALID_STATE);
        assertThat(balance(buyerId)).isEqualByComparingTo("10");
        assertThat(balance(sellerId)).isZero();
        assertThat(walletTransactions.existsByIdempotencyKey("order-payout:" + orderId)).isFalse();
        assertThat(fundsRepository.findById(orderId).orElseThrow().getState()).isEqualTo(OrderFunds.State.REFUNDED);
        assertThat(orderStatus(orderId)).isEqualTo(OrderStatus.REFUNDED);
    }

    @Test
    void keepsLegacyDisputeOpenWhenFundsNeedReconciliation() {
        UUID orderId = completePaidOnlineOrder();
        fundsRepository.deleteById(orderId);
        UUID disputeId = openDispute(orderId);

        assertThatThrownBy(() -> approveDispute(disputeId)).isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED);
        assertThat(disputeRepository.findById(disputeId).orElseThrow().getStatus()).isEqualTo(DisputeStatus.OPEN);
        assertThat(orderStatus(orderId)).isEqualTo(OrderStatus.DISPUTED);
        assertThat(balance(buyerId)).isZero();
    }

    @Test
    void sellerCanConfirmPaidOnlineOrder() {
        var checkout = create(
                PaymentMethod.ONLINE_BANKING,
                List.of(productIds.get(0))
        );

        UUID orderId = checkout.orders().get(0).id();
        transferService.process(incoming(checkout.id()));

        assertThat(orderStatus(orderId))
                .isEqualTo(OrderStatus.PENDING_CONFIRMED);

        Instant originalPaidAt = tx.execute(status ->
                em.find(Order.class, orderId).getPaidAt()
        );

        assertThat(originalPaidAt).isNotNull();

        authenticate(sellerEmail, "USER");

        orders.confirmOrder(orderId);

        tx.executeWithoutResult(status -> {
            var order = em.find(Order.class, orderId);

            assertThat(order.getStatus())
                    .isEqualTo(OrderStatus.CONFIRMED);

            assertThat(order.getConfirmedAt()).isNotNull();

            assertThat(order.getPaidAt())
                    .isEqualTo(originalPaidAt);

            var funds = fundsRepository.findById(orderId)
                    .orElseThrow();

            assertThat(funds.getState())
                    .isEqualTo(OrderFunds.State.HELD);
        });
    }

    @Test
    void sellerCannotConfirmUnpaidOnlineOrder() {
        var checkout = create(
                PaymentMethod.ONLINE_BANKING,
                List.of(productIds.get(0))
        );

        UUID orderId = checkout.orders().get(0).id();

        authenticate(sellerEmail, "USER");

        assertThatThrownBy(() -> orders.confirmOrder(orderId))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.INVALID_ORDER_STATE
                );

        assertThat(orderStatus(orderId))
                .isEqualTo(OrderStatus.PENDING_PAYMENT);
    }

    @Test
    void anotherSellerCannotConfirmPaidOnlineOrder() {
        var checkout = create(
                PaymentMethod.ONLINE_BANKING,
                List.of(productIds.get(0))
        );

        UUID orderId = checkout.orders().get(0).id();

        transferService.process(incoming(checkout.id()));

        authenticate(otherSellerEmail, "USER");

        assertThatThrownBy(() -> orders.confirmOrder(orderId))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.ORDER_NOT_EXISTED
                );

        assertThat(orderStatus(orderId))
                .isEqualTo(OrderStatus.PENDING_CONFIRMED);
    }

    @Test
    void adminCannotShipBeforeSellerConfirmation() {
        var checkout = create(
                PaymentMethod.ONLINE_BANKING,
                List.of(productIds.get(0))
        );

        UUID orderId = checkout.orders().get(0).id();

        transferService.process(incoming(checkout.id()));

        authenticate(buyerEmail, "ADMIN");

        assertThatThrownBy(() -> orders.startShipping(orderId))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.INVALID_ORDER_STATE
                );

        assertThat(orderStatus(orderId))
                .isEqualTo(OrderStatus.PENDING_CONFIRMED);
    }

    @Test
    void repeatedSellerConfirmationIsIdempotent() {
        var checkout = create(
                PaymentMethod.ONLINE_BANKING,
                List.of(productIds.get(0))
        );

        UUID orderId = checkout.orders().get(0).id();

        transferService.process(incoming(checkout.id()));

        authenticate(sellerEmail, "USER");

        orders.confirmOrder(orderId);

        Instant firstConfirmedAt = tx.execute(status ->
                em.find(Order.class, orderId).getConfirmedAt()
        );

        assertThat(firstConfirmedAt).isNotNull();

        orders.confirmOrder(orderId);

        tx.executeWithoutResult(status -> {
            var order = em.find(Order.class, orderId);

            assertThat(order.getStatus())
                    .isEqualTo(OrderStatus.CONFIRMED);

            assertThat(order.getConfirmedAt())
                    .isEqualTo(firstConfirmedAt);

            var funds = fundsRepository.findById(orderId)
                    .orElseThrow();

            assertThat(funds.getState())
                    .isEqualTo(OrderFunds.State.HELD);
        });
    }

    @Test
    void multipleSellersConfirmOnlineOrdersIndependently() {
        var checkout = create(
                PaymentMethod.ONLINE_BANKING,
                productIds.subList(0, 2)
        );

        transferService.process(incoming(checkout.id()));

        UUID firstOrderId = checkout.orders().stream()
                .filter(order -> sellerId.equals(order.sellerId()))
                .findFirst()
                .orElseThrow()
                .id();

        UUID secondOrderId = checkout.orders().stream()
                .filter(order -> otherSellerId.equals(order.sellerId()))
                .findFirst()
                .orElseThrow()
                .id();

        // Both orders initially wait for confirmation.
        assertThat(orderStatus(firstOrderId))
                .isEqualTo(OrderStatus.PENDING_CONFIRMED);

        assertThat(orderStatus(secondOrderId))
                .isEqualTo(OrderStatus.PENDING_CONFIRMED);

        // Seller A confirms their own order.
        authenticate(sellerEmail, "USER");

        orders.confirmOrder(firstOrderId);

        assertThat(orderStatus(firstOrderId))
                .isEqualTo(OrderStatus.CONFIRMED);

        // Seller B's order must remain unchanged.
        assertThat(orderStatus(secondOrderId))
                .isEqualTo(OrderStatus.PENDING_CONFIRMED);

        // Seller B confirms their own order.
        authenticate(otherSellerEmail, "USER");

        orders.confirmOrder(secondOrderId);

        assertThat(orderStatus(secondOrderId))
                .isEqualTo(OrderStatus.CONFIRMED);

        // Both payments remain held independently.
        tx.executeWithoutResult(status -> {
            for (UUID orderId : List.of(firstOrderId, secondOrderId)) {
                var funds = fundsRepository.findById(orderId)
                        .orElseThrow();

                assertThat(funds.getState())
                        .isEqualTo(OrderFunds.State.HELD);
            }
        });
    }

    private UUID completePaidOnlineOrder() {
        var checkout = create(
                PaymentMethod.ONLINE_BANKING,
                List.of(productIds.get(0))
        );

        // 1. Buyer completes online payment.
        transferService.process(incoming(checkout.id()));

        UUID orderId = checkout.orders().get(0).id();

        assertThat(orderStatus(orderId))
                .isEqualTo(OrderStatus.PENDING_CONFIRMED);

        // 2. Seller confirms the paid order.
        authenticate(sellerEmail, "USER");
        orders.confirmOrder(orderId);

        assertThat(orderStatus(orderId))
                .isEqualTo(OrderStatus.CONFIRMED);

        // 3. Admin processes shipping and delivery.
        authenticate(buyerEmail, "ADMIN");

        orders.startShipping(orderId);
        orders.markDelivered(orderId);

        assertThat(orderStatus(orderId))
                .isEqualTo(OrderStatus.DELIVERED);

        // 4. Buyer confirms receipt.
        authenticate(buyerEmail, "USER");
        orders.confirmReceivedByBuyer(orderId);

        assertThat(orderStatus(orderId))
                .isEqualTo(OrderStatus.COMPLETED);

        return orderId;
    }

    private UUID openDispute(UUID orderId) {
        authenticate(buyerEmail, "USER");
        return disputes.createDispute(new DisputeCreationRequest(
                orderId, DisputeReason.DAMAGED, "Item received damaged", List.of())).id();
    }

    private void approveDispute(UUID disputeId) {
        authenticate(otherSellerEmail, "ADMIN");
        try {
            disputes.giveDecisionForDispute(disputeId, new ReviewDisputeRequest(DisputeDecision.APPROVE, "Refund approved"));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private void expireDisputeWindow(UUID orderId) {
        tx.executeWithoutResult(status -> em.find(Order.class, orderId)
                .setReturnDeadline(Instant.now().minusSeconds(1)));
    }

    private BigDecimal balance(UUID userId) {
        return wallets.findByUserId(userId).map(wallet -> wallet.getAvailableBalance()).orElse(BigDecimal.ZERO);
    }

    private OrderStatus orderStatus(UUID orderId) {
        return tx.execute(status -> em.find(Order.class, orderId).getStatus());
    }

    @Test void twoBuyersCannotReserveTheSameProduct() throws Exception {
        var executor=Executors.newFixedThreadPool(2); var start=new CountDownLatch(1);
        try {
            var first=executor.submit(()->compete(start,buyerEmail));
            var second=executor.submit(()->compete(start,otherSellerEmail));
            start.countDown();
            assertThat(List.of(first.get(15,TimeUnit.SECONDS),second.get(15,TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("CREATED","PRODUCT_RESERVED");
        } finally { executor.shutdownNow(); executor.awaitTermination(15,TimeUnit.SECONDS); }
    }

    @Test void cancellingOneCodOrderPersistsTheReducedAmountAndCollectsOnlyTheOther() {
        var checkout=create(PaymentMethod.COD,productIds.subList(0,2));
        var cancelled=checkout.orders().stream().filter(order->order.items().get(0).productId().equals(productIds.get(0))).findFirst().orElseThrow();
        var payable=checkout.orders().stream().filter(order->!order.id().equals(cancelled.id())).findFirst().orElseThrow();
        orders.cancelOrderFromBuyer(cancelled.id());
        tx.executeWithoutResult(status->{
            assertThat(payments.findByCheckoutGroupId(checkout.id()).orElseThrow().getAmount()).isEqualByComparingTo("20");
            assertThat(cartProducts()).hasSize(3);
            assertThat(em.find(Product.class,productIds.get(0)).getReservedCheckoutId()).isNull();
        });
        authenticate(otherSellerEmail,"USER"); orders.confirmOrder(payable.id());
        authenticate(buyerEmail,"ADMIN"); orders.startShipping(payable.id()); orders.markDelivered(payable.id()); orders.receivedCOD(payable.id());
        tx.executeWithoutResult(status->{
            assertThat(payments.findByCheckoutGroupId(checkout.id()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.SUCCESSFUL);
            assertThat(em.find(CheckoutGroup.class,checkout.id()).getStatus()).isEqualTo(CheckoutGroupStatus.PAID);
            assertThat(cartProducts()).containsExactlyInAnyOrder(productIds.get(0),productIds.get(2));
        });
    }

    @Test void cancellingAnUnpaidBankOrderInvalidatesItsWholeQrAndCannotSellANewerHold() {
        var checkout=create(PaymentMethod.ONLINE_BANKING,productIds.subList(0,2));
        var incoming=incoming(checkout.id());
        orders.cancelOrderFromBuyer(checkout.orders().get(0).id());
        var newer=create(PaymentMethod.COD,List.of(productIds.get(0)));
        transferService.process(incoming);
        tx.executeWithoutResult(status->{
            var old=em.find(CheckoutGroup.class,checkout.id());
            assertThat(old.getStatus()).isEqualTo(CheckoutGroupStatus.CANCELLED);
            assertThat(old.getOrders()).allMatch(order->order.getStatus()==OrderStatus.CANCELLED);
            assertThat(em.find(Product.class,productIds.get(0)).getReservedCheckoutId()).isEqualTo(newer.id());
            assertThat(cartProducts()).hasSize(3);
            assertThat(payments.findByCheckoutGroupId(checkout.id()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.FAILED);
        });
    }

    @Test void signedHttpWebhookPaysOnceRejectsTamperingAndAcknowledgesRetries() throws Exception {
        var checkout=create(PaymentMethod.ONLINE_BANKING,productIds.subList(0,2));
        String code=tx.execute(status->payments.findByCheckoutGroupId(checkout.id()).orElseThrow().getPaymentCode());
        long id=System.currentTimeMillis()*1000+ThreadLocalRandom.current().nextInt(1000);
        externalIds.add(Long.toString(id));
        String body="{\"id\":"+id+",\"gateway\":\"test-bank\",\"transactionDate\":\"2026-11-20 10:00:00\",\"accountNumber\":\"test-account\",\"content\":\""+code+"\",\"code\":\""+code+"\",\"description\":\"Người mua chuyển khoản\",\"transferType\":\"in\",\"transferAmount\":30}";
        String timestamp=Long.toString(Instant.now().getEpochSecond());
        var mac=Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec("checkout-integration-test-secret".getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        String signature="sha256="+HexFormat.of().formatHex(mac.doFinal((timestamp+"."+body).getBytes(StandardCharsets.UTF_8)));
        mvc.perform(post("/api/v1/payment_transactions/webhook/sepay").contentType("application/json")
                .header("X-SePay-Timestamp",timestamp).header("X-SePay-Signature",signature).content(body.replace("\"transferAmount\":30","\"transferAmount\":31")))
                .andExpect(status().isUnauthorized());
        for(int retry=0;retry<2;retry++) mvc.perform(post("/api/v1/payment_transactions/webhook/sepay").contentType("application/json")
                .header("X-SePay-Timestamp",timestamp).header("X-SePay-Signature",signature).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true));
        assertPaid(checkout.id());
        tx.executeWithoutResult(status->assertThat(em.createQuery("select count(p) from PaymentTransaction p where p.externalId=:id",Long.class)
                .setParameter("id",Long.toString(id)).getSingleResult()).isEqualTo(1L));
    }

    private String compete(CountDownLatch start,String email) throws Exception {
        start.await(); authenticate(email,"USER");
        try { create(PaymentMethod.COD,List.of(productIds.get(0))); return "CREATED"; }
        catch(com.moldy.moldymarket.common.exception.AppException error) { return error.getErrorCode().name(); }
        finally { SecurityContextHolder.clearContext(); }
    }
    private CheckoutResponse create(PaymentMethod method,List<UUID> ids) {
        return create(method, ids, null);
    }

    private CheckoutResponse create(PaymentMethod method, List<UUID> ids, String voucherCode) {
        var result = checkoutService.createCheckoutGroup(new CheckoutGroupRequest(
                ids.stream().map(id -> new OrderItemRequest(id, null)).toList(),
                "Checkout test",
                "0901234567",
                "Test address",
                method,
                null,
                voucherCode,
                null
        ));

        checkoutIds.add(result.id());
        return result;
    }
    private User user() {
        var user=new User(); user.setEmail("checkout-"+UUID.randomUUID()+"@test.invalid");
        user.setFullName("Checkout test"); user.setStatus(UserStatus.ACTIVE); em.persist(user); em.flush(); userIds.add(user.getId()); return user;
    }
    private IncomingTransfer incoming(UUID checkoutId) {
        String code=tx.execute(status->payments.findByCheckoutGroupId(checkoutId).orElseThrow().getPaymentCode());
        BigDecimal amount=tx.execute(status->payments.findByCheckoutGroupId(checkoutId).orElseThrow().getAmount());
        String externalId="checkout-test-"+UUID.randomUUID(); externalIds.add(externalId);
        return new IncomingTransfer("sepay",externalId,Instant.now(),"test-account","test-bank",null,code,null,code,TransferType.IN,amount,null,"{}");
    }
    private void assertPaid(UUID checkoutId) {
        tx.executeWithoutResult(status -> {
            var group = em.find(CheckoutGroup.class, checkoutId);

            // Checkout payment is successful.
            assertThat(group.getStatus())
                    .isEqualTo(CheckoutGroupStatus.PAID);

            // Every order waits for its own seller.
            assertThat(group.getOrders())
                    .isNotEmpty()
                    .allSatisfy(order -> {
                        assertThat(order.getStatus())
                                .isEqualTo(OrderStatus.PENDING_CONFIRMED);

                        assertThat(order.getPaidAt()).isNotNull();
                        assertThat(order.getConfirmedAt()).isNull();
                    });

            // Products remain sold after successful payment.
            assertThat(em.find(Product.class, productIds.get(0))
                    .getStatus())
                    .isEqualTo(ProductStatus.SOLD);

            assertThat(em.find(Product.class, productIds.get(1))
                    .getStatus())
                    .isEqualTo(ProductStatus.SOLD);
        });
    }
    private List<UUID> cartProducts() {
        return em.createQuery("select i.listingId from CartItem i where i.cart.user.id=:buyer",UUID.class).setParameter("buyer",buyerId).getResultList();
    }
    private void authenticate(String email,String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(email,"unused",List.of(new SimpleGrantedAuthority("ROLE_"+role))));
    }
    private void delete(String query,Collection<?> ids) { em.createQuery(query).setParameter("ids",ids).executeUpdate(); }
}
