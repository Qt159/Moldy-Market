package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.payment.enums.MatchStatus;
import com.moldy.moldymarket.voucher.model.DiscountType;
import com.moldy.moldymarket.voucher.model.Voucher;
import com.moldy.moldymarket.voucher.model.VoucherIssuer;
import com.moldy.moldymarket.store.entity.Store;
import com.moldy.moldymarket.order.dto.response.AdminOrderDetailResponse;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;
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
import com.moldy.moldymarket.wallet.service.WalletService;
import com.moldy.moldymarket.security.PermissionConstants;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import com.moldy.moldymarket.wallet.entity.Withdrawal;
import com.moldy.moldymarket.wallet.enums.WithdrawalStatus;
import com.moldy.moldymarket.wallet.controller.WithdrawalController;
import org.springframework.security.access.AccessDeniedException;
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
import com.moldy.moldymarket.common.storage.entity.StoredFile;
import com.moldy.moldymarket.common.storage.enums.FilePurpose;
import com.moldy.moldymarket.common.storage.enums.FileStatus;
import com.moldy.moldymarket.wallet.dto.request.SubmitEvidenceRequest;
import com.moldy.moldymarket.wallet.service.TransferEvidenceService;
import java.nio.file.Path;
import com.moldy.moldymarket.common.storage.dto.request.PresignedUrlRequest;
import com.moldy.moldymarket.common.storage.service.FileStorageService;
import com.moldy.moldymarket.order.repository.OrderStatusHistoryRepository;
import com.moldy.moldymarket.security.user.CustomUserDetails;
import com.moldy.moldymarket.store.dto.request.CreateStoreRequest;
import com.moldy.moldymarket.store.dto.request.AddStaffRequest;
import com.moldy.moldymarket.store.service.StoreService;
import com.moldy.moldymarket.store.service.StoreStaffService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
        properties.add("spring.jpa.properties.hibernate.session_factory.statement_inspector",
                () -> QueryCounter.class.getName());
        properties.add("app.storage.local-s3", () -> Boolean.getBoolean("moldy.test.local-s3"));
        properties.add("aws.s3.bucket-name", () -> "moldy-market-local");
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "create");
    }

    public static class QueryCounter implements org.hibernate.resource.jdbc.spi.StatementInspector {
        static final ThreadLocal<Integer> count = new ThreadLocal<>();
        public String inspect(String sql) {
            if (count.get() != null) count.set(count.get() + 1);
            return sql;
        }
    }

    @BeforeAll
    static void migrateOrderFunds(@Autowired JdbcTemplate jdbc) throws Exception {
        jdbc.execute(Files.readString(Path.of("deploy/sql/20261206-order-funds.sql")));
        jdbc.execute(Files.readString(Path.of("deploy/sql/20261206-voucher-redemptions.sql")));
        jdbc.execute("ALTER TABLE voucher_redemptions ADD UNIQUE (checkout_id)");
        jdbc.execute(Files.readString(Path.of("deploy/sql/20261206-voucher-redemptions.sql")));
        jdbc.execute(Files.readString(Path.of("deploy/sql/20261225-settlement-audit-actions.sql")));
        jdbc.execute(Files.readString(Path.of("deploy/sql/20261206-withdrawal-hardening.sql")));
        jdbc.execute(Files.readString(Path.of("deploy/sql/20261226-transfer-claims.sql")));
        var invalidAccountMigration = Files.readString(Path.of("deploy/sql/20261226-invalid-settlement-account.sql"));
        jdbc.execute(invalidAccountMigration);
        jdbc.execute(invalidAccountMigration);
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
    @Autowired WalletService walletService;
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
                delete("delete from OrderStatusHistory h where h.orderId in (select o.id from Order o where o.checkoutGroup.id in :ids)", checkoutIds);
                delete("delete from DisputeRequest d where d.orderId in (select o.id from Order o where o.checkoutGroup.id in :ids)", checkoutIds);
                delete("delete from OrderFunds f where f.orderId in (select o.id from Order o where o.checkoutGroup.id in :ids)", checkoutIds);
                delete("delete from Payment p where p.checkoutGroupId in :ids",checkoutIds);
                delete("delete from OrderItem i where i.order.checkoutGroup.id in :ids",checkoutIds);
                delete("delete from Order o where o.checkoutGroup.id in :ids",checkoutIds);
                delete("delete from CheckoutVoucher v where v.checkoutGroupId in :ids",checkoutIds);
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
            if (!userIds.isEmpty()) {
                delete("delete from UserRole r where r.user.id in :ids", userIds);
                em.createQuery("select s from StoreStaff s where s.user.id in :ids",
                        com.moldy.moldymarket.store.entity.StoreStaff.class)
                        .setParameter("ids", userIds).getResultList().forEach(em::remove);
                em.flush();
            }
            if(!userIds.isEmpty()) delete("delete from Store s where s.ownerId in :ids",userIds);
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

    private UsernamePasswordAuthenticationToken account(UUID id) {
        var details = mock(CustomUserDetails.class);
        when(details.getUserId()).thenReturn(id);
        return new UsernamePasswordAuthenticationToken(details, null, List.of(
                new SimpleGrantedAuthority("ROLE_USER"), new SimpleGrantedAuthority("STORE_STATS_VIEW")));
    }

    @Test void emptyOrdersAndInvalidAnalyticsAreClientResponses() throws Exception {
        mvc.perform(get("/api/v1/orders/me").with(SecurityMockMvcRequestPostProcessors.user(buyerEmail)
                .authorities(new SimpleGrantedAuthority("ROLE_USER"), new SimpleGrantedAuthority("ORDER_TRACK"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isArray()).andExpect(jsonPath("$.data").isEmpty());
        for (var query : List.of("revenue?from=2026-12-27&to=2026-12-26", "top-products?limit=21")) {
            mvc.perform(get("/api/v1/analytics/seller/" + query)
                    .with(SecurityMockMvcRequestPostProcessors.authentication(account(sellerId))))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
    }

    private List<String> race(Runnable first, Runnable second) throws Exception {
        var start = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var tasks = List.of(first, second).stream().map(action -> pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                try {
                    action.run();
                    return "OK";
                } catch (AppException ex) {
                    return ex.getErrorCode().name();
                }
            })).toList();
            return List.of(tasks.get(0).get(30, TimeUnit.SECONDS), tasks.get(1).get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void concurrentRegistrationsHaveOnlyOneWinner(@Autowired StoreService stores) throws Exception {
        var owner = account(buyerId);
        assertThat(race(
                () -> stores.registerStore(owner, new CreateStoreRequest("Shop A", "desc", "addr")),
                () -> stores.registerStore(owner, new CreateStoreRequest("Shop B", "desc", "addr"))))
                .containsExactlyInAnyOrder("OK", "STORE_ALREADY_EXISTS");
    }

    @Test void simultaneousMembershipAndOwnershipAreExclusive(@Autowired StoreService stores,
                                                               @Autowired StoreStaffService staff) throws Exception {
        tx.executeWithoutResult(s -> addStore(sellerId, productIds.get(0)));
        var candidate = account(buyerId);
        var owner = account(sellerId);
        var outcome = race(
                () -> stores.registerStore(candidate, new CreateStoreRequest("Shop C", "desc", "addr")),
                () -> staff.addStaff(owner, new AddStaffRequest(buyerEmail, Set.of())));
        assertThat(outcome).containsOnlyOnce("OK")
                .containsAnyOf("STAFF_ALREADY_EMPLOYED", "CANNOT_ADD_STORE_OWNER_AS_STAFF");
    }

    @Test void twoStaffInvitationsCannotExceedTen(@Autowired StoreStaffService staff) throws Exception {
        tx.executeWithoutResult(s -> {
            var store = addStore(sellerId, productIds.get(0));
            for (int i = 0; i < 9; i++) {
                em.persist(new com.moldy.moldymarket.store.entity.StoreStaff(store, user(), Set.of()));
            }
        });
        var owner = account(sellerId);
        assertThat(race(
                () -> staff.addStaff(owner, new AddStaffRequest(buyerEmail, Set.of())),
                () -> staff.addStaff(owner, new AddStaffRequest(otherSellerEmail, Set.of()))))
                .containsExactlyInAnyOrder("OK", "STORE_STAFF_LIMIT_REACHED");
    }

    @Test void historyAndSellerNotificationCommitOnceAfterPayment(@Autowired OrderStatusHistoryRepository history,
                                                                   @Autowired JdbcTemplate jdbc) {
        var checkout = create(PaymentMethod.ONLINE_BANKING, List.of(productIds.get(0)));
        var id = checkout.orders().get(0).id();
        var sql = "select count(*) from notifications where user_id=? and reference_type='ORDER' and reference_id=?";
        assertThat(jdbc.queryForObject(sql, Integer.class, sellerId, id.toString())).isZero();
        var bank = incoming(checkout.id());
        doThrow(new IllegalStateException("rollback")).when(carts).removePurchasedItems(any(), anyCollection());
        assertThatThrownBy(() -> transferService.process(bank)).isInstanceOf(RuntimeException.class);
        reset(carts);
        assertThat(history.findByOrderIdOrderByCreatedAtAsc(id)).hasSize(1);
        assertThat(jdbc.queryForObject(sql, Integer.class, sellerId, id.toString())).isZero();
        transferService.process(bank);
        transferService.process(bank);
        assertThat(jdbc.queryForObject(sql, Integer.class, sellerId, id.toString())).isOne();
        authenticate(sellerEmail, "USER");
        orders.confirmOrder(id);
        orders.confirmOrder(id);
        var rows = history.findByOrderIdOrderByCreatedAtAsc(id);
        assertThat(rows).extracting(row -> row.getToStatus()).containsExactly(
                OrderStatus.PENDING_PAYMENT, OrderStatus.PENDING_CONFIRMED, OrderStatus.CONFIRMED);
        assertThat(rows.get(0).getActorId()).isEqualTo(buyerId);
        assertThat(rows.get(1).getActorId()).isNull();
        assertThat(rows.get(2).getActorId()).isEqualTo(sellerId);
        assertThat(jdbc.queryForObject(sql, Integer.class, buyerId, id.toString())).isOne();
    }

    @Test void codNotifiesSellerImmediatelyAndRecordsCancellation(@Autowired OrderStatusHistoryRepository history,
                                                                  @Autowired JdbcTemplate jdbc) {
        var checkout = create(PaymentMethod.COD, List.of(productIds.get(0)));
        var id = checkout.orders().get(0).id();
        assertThat(jdbc.queryForObject("select count(*) from notifications where user_id=? and reference_id=?",
                Integer.class, sellerId, id.toString())).isOne();
        orders.expireSellerConfirmation(id, Instant.now().plus(2, ChronoUnit.DAYS));
        var rows = history.findByOrderIdOrderByCreatedAtAsc(id);
        assertThat(rows).hasSize(2);
        assertThat(rows.get(1).getToStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(rows.get(1).getNote()).contains("deadline");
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

    @Test
    @org.springframework.transaction.annotation.Transactional
    void processingAccountRequiresAdminAndPortalPermissionAndIsAudited(
            @Autowired WithdrawalController controller, @Autowired JdbcTemplate jdbc) {
        var withdrawal = new Withdrawal();
        withdrawal.setAmount(BigDecimal.valueOf(100000));
        withdrawal.setBankName("Test");
        withdrawal.setBankAccountHolder("Test Seller");
        withdrawal.setBankAccountNumber("0123456789");
        withdrawal.setWalletId(1L);
        withdrawal.setIdempotencyKey(UUID.randomUUID().toString());
        withdrawal.setStatus(WithdrawalStatus.PROCESSING);
        em.persist(withdrawal);
        Long id = withdrawal.getId();
        assertThatThrownBy(() -> controller.getDetail(id)).isInstanceOf(AccessDeniedException.class);
        authenticate(otherSellerEmail, "ADMIN");
        assertThatThrownBy(() -> controller.getDetail(id)).isInstanceOf(AccessDeniedException.class);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                otherSellerEmail, "unused", List.of(new SimpleGrantedAuthority("ROLE_ADMIN"),
                new SimpleGrantedAuthority("ADMIN_PORTAL_ACCESS"))));
        controller.claim(id);
        var result = controller.getDetail(id);
        assertThat(result.getHeaders().getCacheControl()).contains("no-store");
        em.flush();
        assertThat(jdbc.queryForObject("""
                select count(*) from admin_audit_entries
                where action = 'WITHDRAWAL_ACCOUNT_VIEW' and actor_id = ? and target_id = ?
                """, Integer.class, otherSellerId, new UUID(0, id))).isOne();
    }

    private Store addStore(UUID owner, UUID product) {
        var store = new Store(owner, "Shop-" + owner, "Test", "Address");
        em.persist(store);
        ReflectionTestUtils.setField(em.find(Product.class, product), "storeId", store.getId());
        return store;
    }

    private Voucher addVoucher(Store store) {
        var voucher = new Voucher();
        voucher.setCode("TEST-" + UUID.randomUUID().toString().toUpperCase(Locale.ROOT));
        voucher.setIssuer(store == null ? VoucherIssuer.PLATFORM : VoucherIssuer.STORE);
        voucher.setStore(store);
        voucher.setDiscountType(DiscountType.FIXED);
        voucher.setDiscountValue(store == null ? BigDecimal.valueOf(6) : BigDecimal.valueOf(2));
        voucher.setRemainingQuantity(1);
        voucher.setExpiredAt(Instant.now().plusSeconds(3600));
        em.persist(voucher);
        voucherIds.add(voucher.getId());
        return voucher;
    }

    private CheckoutResponse checkoutWithBothVouchers(PaymentMethod method) {
        var codes = tx.execute(status -> {
            var store = addStore(sellerId, productIds.get(0));
            addStore(otherSellerId, productIds.get(1));
            return List.of(addVoucher(null).getCode(), addVoucher(store).getCode());
        });
        return create(method, productIds.subList(0, 2), codes.get(0), codes.get(1));
    }

    private void assertVoucherBalance(int platform, int shop) {
        tx.executeWithoutResult(status -> {
            assertThat(em.find(Voucher.class, voucherIds.get(0)).getRemainingQuantity()).isEqualTo(platform);
            assertThat(em.find(Voucher.class, voucherIds.get(1)).getRemainingQuantity()).isEqualTo(shop);
            assertThat(((Number) em.createNativeQuery("select count(*) from voucher_redemptions where user_id = ?1")
                    .setParameter(1, buyerId).getSingleResult()).intValue()).isEqualTo(2 - platform - shop);
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void codRestoresOnlyTheCancelledShopsVoucherUntilFinalCancellation(boolean shopFirst) {
        var checkout = checkoutWithBothVouchers(PaymentMethod.COD);
        assertVoucherBalance(0, 0);
        var first = checkout.orders().stream().filter(o -> sellerId.equals(o.sellerId()) == shopFirst)
                .findFirst().orElseThrow();
        var last = checkout.orders().stream().filter(o -> !first.id().equals(o.id())).findFirst().orElseThrow();
        orders.cancelOrderFromBuyer(first.id());
        assertVoucherBalance(0, shopFirst ? 1 : 0);
        var updated = checkoutService.getCheckoutById(checkout.id());
        assertThat(updated.platformVoucher().code()).isEqualTo(checkout.platformVoucher().code());
        assertThat(updated.storeVoucher() == null).isEqualTo(shopFirst);
        assertThat(updated.totalAmount().add(updated.discountAmount()))
                .isEqualByComparingTo(shopFirst ? "20" : "10");
        assertThat(payments.findByCheckoutGroupId(checkout.id()).orElseThrow().getAmount())
                .isEqualByComparingTo(last.totalAmount());
        authenticate(otherSellerEmail, "ADMIN");
        orders.cancelOrderByAdmin(last.id(), "Cancel remaining COD order");
        assertVoucherBalance(1, 1);
    }

    @Test void confirmationTimeoutRefundsEachPaidOrderOnlyOnceAndRestoresVouchersByShop() {
        var checkout = checkoutWithBothVouchers(PaymentMethod.ONLINE_BANKING);
        transferService.process(incoming(checkout.id()));
        var shop = checkout.orders().stream().filter(o -> sellerId.equals(o.sellerId())).findFirst().orElseThrow();
        var other = checkout.orders().stream().filter(o -> !shop.id().equals(o.id())).findFirst().orElseThrow();
        var paidAt = em.find(Order.class, shop.id()).getPaidAt();
        var deadline = paidAt.plusSeconds(86400);
        assertThat(orders.getAdminOrderDetail(shop.id()).confirmationDeadline()).isEqualTo(deadline);
        orders.expireSellerConfirmation(shop.id(), deadline.minusSeconds(1));
        assertThat(orders.findExpiredConfirmations(deadline)).contains(shop.id());
        orders.expireSellerConfirmation(shop.id(), deadline);
        orders.expireSellerConfirmation(shop.id(), deadline.plusSeconds(1));
        var detail = orders.getAdminOrderDetail(shop.id());
        assertThat(detail.cancelledBy()).isEqualTo(CancelledBy.SYSTEM);
        assertThat(detail.refundedAmount()).isEqualByComparingTo(shop.totalAmount());
        assertThat(balance(buyerId)).isEqualByComparingTo(shop.totalAmount());
        assertThat(em.find(Product.class, productIds.get(0)).getStatus()).isEqualTo(ProductStatus.ACTIVE);
        assertThat(em.find(Order.class, other.id()).getStatus()).isEqualTo(OrderStatus.PENDING_CONFIRMED);
        assertVoucherBalance(0, 1);
        orders.expireSellerConfirmation(other.id(), deadline.plusSeconds(2));
        assertVoucherBalance(1, 1);
        assertThat(balance(buyerId)).isEqualByComparingTo(checkout.totalAmount());
    }

    @Test void missingFundsBlockTimeoutWithoutReleasingTheSoldItem() {
        var checkout = create(PaymentMethod.ONLINE_BANKING, productIds.subList(0, 2));
        transferService.process(incoming(checkout.id()));
        var row = checkout.orders().get(0);
        var productId = row.items().get(0).productId();
        tx.executeWithoutResult(status -> em.remove(em.find(OrderFunds.class, row.id())));
        var due = Instant.now().plusSeconds(90000);
        assertThatThrownBy(() -> orders.expireSellerConfirmation(row.id(), due))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED);
        assertThat(em.find(Order.class, row.id()).getStatus()).isEqualTo(OrderStatus.PENDING_CONFIRMED);
        assertThat(em.find(Product.class, productId).getStatus()).isEqualTo(ProductStatus.SOLD);
        assertThat(balance(buyerId)).isZero();
    }

    private void authenticatePortalAdmin(String email) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                email, "unused", List.of(new SimpleGrantedAuthority("ROLE_ADMIN"),
                new SimpleGrantedAuthority("ADMIN_PORTAL_ACCESS"))));
    }

    @Test void onlyOneAdminCanClaimAnUnpaidSettlement(
            @Autowired com.moldy.moldymarket.order.controller.AdminOrderController controller) throws Exception {
        var checkout = create(PaymentMethod.ONLINE_BANKING, productIds.subList(0, 2));
        transferService.process(incoming(checkout.id()));
        var orderId = checkout.orders().get(0).id();
        tx.executeWithoutResult(status -> em.find(OrderFunds.class, orderId)
                .requestBankTransfer("Test", "0123456789", "Seller", Instant.now()));
        var winner = competeForClaim(() -> controller.claimSettlement(orderId));
        authenticatePortalAdmin(winner);
        var details = controller.getSettlement(orderId);
        assertThat(details.getHeaders().getCacheControl()).contains("no-store");
        assertThat(details.getBody().data().settlement().bankAccountNumber()).isEqualTo("0123456789");
        authenticatePortalAdmin(winner.equals(sellerEmail) ? otherSellerEmail : sellerEmail);
        assertThat(controller.getSettlement(orderId).getBody().data().settlement().bankAccountNumber())
                .isEqualTo("****6789");
        assertThat(fundsService.getPendingBankSettlements(PageRequest.of(0, 20)).content())
                .allSatisfy(row -> assertThat(row.bankAccountNumber()).isEqualTo("****6789"));
    }

    @Test void onlyOneAdminCanClaimAProcessingWithdrawal(@Autowired WithdrawalController controller) throws Exception {
        var id = tx.execute(status -> {
            var withdrawal = new Withdrawal();
            withdrawal.setBankName("Test");
            withdrawal.setBankAccountHolder("Test Recipient");
            withdrawal.setBankAccountNumber("0123456789");
            withdrawal.setAmount(BigDecimal.TEN);
            withdrawal.setStatus(WithdrawalStatus.PROCESSING);
            withdrawal.setWalletId(1L);
            withdrawal.setIdempotencyKey(UUID.randomUUID().toString());
            em.persist(withdrawal);
            return withdrawal.getId();
        });
        try {
            var winner = competeForClaim(() -> controller.claim(id));
            authenticatePortalAdmin(winner.equals(sellerEmail) ? otherSellerEmail : sellerEmail);
            var other = controller.getDetail(id).getBody().data();
            assertThat(other.claimed()).isTrue();
            assertThat(other.claimedByMe()).isFalse();
            assertThat(other.bankAccountNumber()).isNull();
            authenticatePortalAdmin(winner);
            controller.claim(id);
            assertThat(controller.getDetail(id).getBody().data().bankAccountNumber()).isEqualTo("0123456789");
        } finally {
            tx.executeWithoutResult(status -> em.remove(em.find(Withdrawal.class, id)));
        }
    }

    private String competeForClaim(Runnable claim) throws Exception {
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var attempts = List.of(sellerEmail, otherSellerEmail).stream().map(admin ->
                    pool.submit(() -> {
                        start.await();
                        try {
                            authenticatePortalAdmin(admin);
                            claim.run();
                            return admin;
                        } catch (AppException ex) {
                            assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.DATA_CONFLICT);
                            return (String) null;
                        } finally {
                            SecurityContextHolder.clearContext();
                        }
                    })).toList();
            start.countDown();
            var winners = new ArrayList<String>();
            for (var attempt : attempts) {
                var winner = attempt.get(20, TimeUnit.SECONDS);
                if (winner != null) winners.add(winner);
            }
            assertThat(winners).hasSize(1);
            return winners.get(0);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void confirmedBankOrderRefundRestoresStockAndOnlyTheShopVoucher() {
        var checkout = checkoutWithBothVouchers(PaymentMethod.ONLINE_BANKING);
        assertThat(checkout.storeVoucher().discountAmount()).isEqualByComparingTo("2");
        assertThat(checkout.platformVoucher().discountAmount()).isEqualByComparingTo("6");
        assertThat(checkout.discountAmount()).isEqualByComparingTo("8");
        assertThat(checkout.totalAmount()).isEqualByComparingTo("22");
        assertThat(checkout.paymentResponse().amount()).isEqualByComparingTo(checkout.totalAmount());
        assertThat(checkout.paymentResponse().qrBankUrl()).contains("&amount=22&");
        transferService.process(incoming(checkout.id()));
        var shop = checkout.orders().stream().filter(o -> sellerId.equals(o.sellerId())).findFirst().orElseThrow();
        authenticate(sellerEmail, "USER");
        assertThat(orders.getPendingPersonalSales(1).content()).isEmpty();
        orders.confirmOrder(shop.id());
        authenticate(otherSellerEmail, "ADMIN");
        orders.cancelOrderByAdmin(shop.id(), "Refund before shipping");
        var detail = orders.getAdminOrderDetail(shop.id());
        assertThat(detail.cancelledBy()).isEqualTo(CancelledBy.ADMIN);
        assertThat(detail.cancelReason()).isEqualTo("Refund before shipping");
        assertThat(detail.refundStatus()).isEqualTo(AdminOrderDetailResponse.RefundStatus.REFUNDED);
        assertThat(detail.refundedAmount()).isEqualByComparingTo(shop.totalAmount());
        assertThatThrownBy(() -> orders.cancelOrderByAdmin(shop.id(), "Retry")).isInstanceOf(AppException.class);
        assertThat(balance(buyerId)).isEqualByComparingTo(shop.totalAmount());
        assertThat(em.find(Product.class, productIds.get(0)).getStatus()).isEqualTo(ProductStatus.ACTIVE);
        assertVoucherBalance(0, 1);
    }

    private void assertWallet(String email, int held, int pending, int available) throws Exception {
        mvc.perform(get("/api/v1/wallets/me")
                        .with(SecurityMockMvcRequestPostProcessors.user(email)
                                .authorities(new SimpleGrantedAuthority(PermissionConstants.WALLET_VIEW))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.heldBalance").value(held))
                .andExpect(jsonPath("$.data.pendingSettlementBalance").value(pending))
                .andExpect(jsonPath("$.data.availableBalance").value(available))
                .andExpect(jsonPath("$.data.pendingWithdrawBalance").value(0));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void storeProceedsBelongOnlyToOwnerWhileStaffKeepsPersonalSales(boolean ownerHasBank) throws Exception {
        // A legacy shop order still records the listing author as seller.
        UUID shopOrderId = completePaidOnlineOrder();
        tx.executeWithoutResult(status -> {
            var store = addStore(otherSellerId, productIds.get(0));
            em.find(Order.class, shopOrderId).setStoreId(store.getId());
            if (ownerHasBank) {
                var owner = em.find(User.class, otherSellerId);
                owner.setBankName("Owner bank");
                owner.setBankAccountNumber("0000123456");
            }
        });
        var personal = create(PaymentMethod.ONLINE_BANKING, List.of(productIds.get(2)));
        transferService.process(incoming(personal.id()));
        assertWallet(sellerEmail, 30, 0, 0);
        assertWallet(otherSellerEmail, 10, 0, 0);

        expireDisputeWindow(shopOrderId);
        fundsService.releaseIfDue(shopOrderId, Instant.now());
        fundsService.releaseIfDue(shopOrderId, Instant.now());
        assertWallet(sellerEmail, 30, 0, 0);
        if (ownerHasBank) {
            assertWallet(otherSellerEmail, 0, 10, 0);
            tx.executeWithoutResult(status -> em.find(OrderFunds.class, shopOrderId)
                    .completeBankTransfer(UUID.randomUUID(), Instant.now()));
            assertWallet(otherSellerEmail, 0, 0, 0);
            assertWallet(sellerEmail, 30, 0, 0);
        } else {
            assertWallet(otherSellerEmail, 0, 0, 10);
        }
    }

    private UUID claimedStorePayout() {
        UUID orderId = completePaidOnlineOrder();
        tx.executeWithoutResult(status -> {
            var store = addStore(otherSellerId, productIds.get(0));
            em.find(Order.class, orderId).setStoreId(store.getId());
            var owner = em.find(User.class, otherSellerId);
            owner.setBankName("Test bank");
            owner.setBankAccountNumber("0012345678");
        });
        expireDisputeWindow(orderId);
        fundsService.releaseIfDue(orderId, Instant.now());
        fundsService.claimSettlement(orderId, buyerId);
        return orderId;
    }

    @Test void invalidAccountPaysOnlyShopOwnerOnceAndNotifiesOwner(
            @Autowired JdbcTemplate jdbc, @Autowired TransferEvidenceService evidence) throws Exception {
        var id = claimedStorePayout();
        var url = "/api/v1/admin/orders/" + id + "/settlement/invalid-account";
        var admin = SecurityMockMvcRequestPostProcessors.user(buyerEmail)
                .authorities(new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority("ADMIN_PORTAL_ACCESS"));
        var body = """
                {"reason":"  Recipient name mismatch  ","confirmedNotTransferred":true}
                """;
        mvc.perform(post(url).with(SecurityMockMvcRequestPostProcessors.user(sellerEmail))
                .contentType("application/json").content(body)).andExpect(status().isForbidden());
        for (var invalid : List.of(body.replace("true", "false"), body.replace("Recipient name mismatch", ""),
                "{\"reason\":\"Invalid account\"}")) {
            mvc.perform(post(url).with(admin).contentType("application/json").content(invalid))
                    .andExpect(status().isBadRequest());
        }
        assertWallet(otherSellerEmail, 0, 10, 0);
        tx.executeWithoutResult(status -> em.find(User.class, otherSellerId).setBankAccountNumber("0098765432"));
        mvc.perform(post(url).with(admin).contentType("application/json").content(body)).andExpect(status().isOk());
        mvc.perform(post(url).with(admin).contentType("application/json").content(body)).andExpect(status().is4xxClientError());
        assertThatThrownBy(() -> fundsService.completeBankTransfer(id, List.of(UUID.randomUUID()), null, buyerId))
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_ESCROW_STATE);
        authenticatePortalAdmin(buyerEmail);
        assertThatThrownBy(() -> evidence.submitLater(new SubmitEvidenceRequest(
                "ORDER_PAYOUT", id.toString(), null, List.of(UUID.randomUUID()))))
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_ESCROW_STATE);
        var funds = fundsRepository.findById(id).orElseThrow();
        assertThat(funds.getState()).isEqualTo(OrderFunds.State.BANK_ACCOUNT_INVALID);
        assertThat(funds.getInvalidBankReason()).isEqualTo("Recipient name mismatch");
        assertThat(funds.getTransferClaim().getAdminId()).isEqualTo(buyerId);
        assertThat(funds.getFallbackWalletOwnerId()).isEqualTo(otherSellerId);
        assertThat(funds.getSettledAt()).isNotNull();
        assertThat(funds.getTransferEvidenceFileId()).isNull();
        assertThat(funds.getSettlementBankAccountNumber()).isEqualTo("0012345678");
        assertThat(em.find(User.class, otherSellerId).getBankAccountNumber()).isEqualTo("0098765432");
        assertWallet(otherSellerEmail, 0, 0, 10);
        assertWallet(sellerEmail, 0, 0, 0);
        assertThat(jdbc.queryForObject("""
                select count(*) from wallet_transaction where reference_type='ORDER_PAYOUT' and reference_id=?
                """, Integer.class, id.toString())).isOne();
        assertThat(jdbc.queryForList("""
                select user_id from notifications where reference_type='WALLET' and reference_id=?
                and content like '%Recipient name mismatch%'
                """, UUID.class, id.toString())).containsExactly(otherSellerId);
    }

    // Opt in with -Dmoldy.test.local-s3=true and the local-s3 profile's bucket on 127.0.0.1:8333.
    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "moldy.test.local-s3", matches = "true")
    void uploadAndReadLocalSettlementProof(@Autowired FileStorageService files) throws Exception {
        var id = claimedStorePayout();
        authenticatePortalAdmin(buyerEmail);
        var png = new java.io.ByteArrayOutputStream();
        var image = new java.awt.image.BufferedImage(40, 24, java.awt.image.BufferedImage.TYPE_INT_RGB);
        image.setRGB(1, 1, 0x33cc99);
        javax.imageio.ImageIO.write(image, "png", png);
        var request = new PresignedUrlRequest();
        request.setPurpose(FilePurpose.TRANSFER_EVIDENCE);
        request.setFilename("proof.png");
        request.setContentType("image/png");
        request.setFileSize((long) png.size());
        var upload = files.createUploadUrl(buyerId, request);
        assertThat(upload.uploadUrl()).startsWith("http://127.0.0.1:8333/moldy-market-local/");
        var http = HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(5)).build();
        var put = HttpRequest.newBuilder(URI.create(upload.uploadUrl())).header("Content-Type", "image/png")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(png.toByteArray())).build();
        var result = http.send(put, HttpResponse.BodyHandlers.ofString());
        assertThat(result.statusCode()).isEqualTo(200);
        assertThatThrownBy(() -> files.confirmUpload(upload.fileId(), sellerId)).isInstanceOf(AppException.class);
        assertThat(files.confirmUpload(upload.fileId(), buyerId).status()).isEqualTo(FileStatus.AVAILABLE);
        assertThatThrownBy(() -> files.generateDownloadUrl(upload.fileId(), sellerId)).isInstanceOf(AppException.class);
        fundsService.completeBankTransfer(id, List.of(upload.fileId()), "Local proof", buyerId);
        var evidence = fundsService.getSettlement(id, buyerId).evidence();
        assertThat(evidence.media()).hasSize(1);
        var view = evidence.media().get(0).viewUrl();
        assertThat(view).startsWith("http://127.0.0.1:8333/moldy-market-local/");
        var get = HttpRequest.newBuilder(URI.create(view)).GET().build();
        var downloaded = http.send(get, HttpResponse.BodyHandlers.ofByteArray());
        assertThat(downloaded.statusCode()).isEqualTo(200);
        assertThat(downloaded.body()).isEqualTo(png.toByteArray());
        assertWallet(otherSellerEmail, 0, 0, 0);
    }

    @Test void bankCompletionAndWalletFallbackAreMutuallyExclusive() throws Exception {
        var id = claimedStorePayout();
        var fileId = tx.execute(status -> {
            var file = StoredFile.builder().ownerId(buyerId).objectKey("test/" + id).originalFilename("test.jpg")
                    .contentType("image/jpeg").expectedFileSize(50L).actualFileSize(50L)
                    .purpose(FilePurpose.TRANSFER_EVIDENCE).status(FileStatus.AVAILABLE).build();
            em.persist(file);
            return file.getId();
        });
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var results = List.of(true, false).stream().map(bank -> pool.submit(() -> {
                start.await();
                try {
                    authenticatePortalAdmin(buyerEmail);
                    if (bank) fundsService.completeBankTransfer(id, List.of(fileId), "Transfer done", buyerId);
                    else fundsService.settleInvalidAccount(id, buyerId, "Account not found", true);
                    return true;
                } catch (AppException ex) {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_ESCROW_STATE);
                    return false;
                } finally {
                    SecurityContextHolder.clearContext();
                }
            })).toList();
            start.countDown();
            boolean sent = results.get(0).get(30, TimeUnit.SECONDS);
            assertThat(results.get(1).get(30, TimeUnit.SECONDS)).isNotEqualTo(sent);
            var funds = fundsRepository.findById(id).orElseThrow();
            assertThat(funds.getState()).isEqualTo(sent ? OrderFunds.State.BANK_TRANSFER_COMPLETED
                    : OrderFunds.State.BANK_ACCOUNT_INVALID);
            assertThat(funds.getTransferEvidenceFileId()).isEqualTo(sent ? fileId : null);
            assertWallet(otherSellerEmail, 0, 0, sent ? 0 : 10);
            assertWallet(sellerEmail, 0, 0, 0);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void pendingSettlementsUseStoreOwnerAndAtMostTwoQueriesPerPage(@Autowired JdbcTemplate jdbc) throws Exception {
        var checkout = create(PaymentMethod.ONLINE_BANKING, productIds.subList(0, 2));
        transferService.process(incoming(checkout.id()));
        tx.executeWithoutResult(status -> {
            var store = addStore(otherSellerId, productIds.get(0));
            for (var row : checkout.orders()) {
                var order = em.find(Order.class, row.id());
                if (sellerId.equals(row.sellerId())) order.setStoreId(store.getId());
                em.find(OrderFunds.class, row.id()).requestBankTransfer("Test", "012345", "Seller", Instant.now());
            }
        });
        assertThat(jdbc.queryForList(Files.readString(Path.of("deploy/audit/settlement-recipients.sql"))))
                .anySatisfy(row -> {
                    assertThat(row.get("seller_id")).isEqualTo(sellerId);
                    assertThat(row.get("owner_id")).isEqualTo(otherSellerId);
                });
        authenticate(sellerEmail, "USER");
        assertThat(walletService.getMyWallet().pendingSettlementBalance()).isZero();
        authenticate(otherSellerEmail, "USER");
        assertThat(walletService.getMyWallet().pendingSettlementBalance()).isEqualByComparingTo(checkout.totalAmount());
        for (int size : List.of(1, 2)) {
            QueryCounter.count.set(0);
            try {
                var page = fundsService.getPendingBankSettlements(PageRequest.of(0, size));
                assertThat(page.content()).hasSize(size).allSatisfy(r -> assertThat(r.sellerId()).isEqualTo(otherSellerId));
                assertThat(QueryCounter.count.get()).isBetween(1, 2);
            } finally {
                QueryCounter.count.remove();
            }
        }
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

    private UUID completedCodForReconciliation() {
        UUID id = create(PaymentMethod.COD, List.of(productIds.get(0))).orders().get(0).id();
        authenticate(sellerEmail, "USER");
        orders.confirmOrder(id);
        authenticate(buyerEmail, "ADMIN");
        orders.startShipping(id);
        orders.markDelivered(id);
        orders.receivedCOD(id);
        authenticate(buyerEmail, "USER");
        orders.confirmReceivedByBuyer(id);
        return id;
    }

    private void migrateLegacyFunds(JdbcTemplate jdbc) throws Exception {
        jdbc.execute(Files.readString(Path.of("deploy/sql/20261227-order-funds-reconciliation.sql")));
    }

    private void confirmUnpaid(JdbcTemplate jdbc, UUID id, UUID owner, boolean confirmed) throws Exception {
        String review = Files.readString(Path.of("deploy/operations/confirm-unpaid-cod.sql"));
        tx.executeWithoutResult(status -> {
            jdbc.execute(review);
            jdbc.queryForObject("select pg_temp.confirm_unpaid_cod(?, ?, ?, ?, ?, ?)", Object.class,
                    id, em.find(Order.class, id).getOrderCode(), owner, BigDecimal.TEN, "Test review", confirmed);
        });
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void reviewedLegacyCodUsesOnlyApprovedShopOwner(boolean bank, @Autowired JdbcTemplate jdbc) throws Exception {
        var id = completedCodForReconciliation();
        tx.executeWithoutResult(status -> {
            var store = addStore(otherSellerId, productIds.get(0));
            em.find(Order.class, id).setStoreId(store.getId());
            if (bank) {
                var owner = em.find(User.class, otherSellerId);
                owner.setBankName("Test bank");
                owner.setBankAccountNumber("0012345678");
            }
        });
        expireDisputeWindow(id);
        fundsRepository.deleteById(id);
        migrateLegacyFunds(jdbc);
        assertThatThrownBy(() -> confirmUnpaid(jdbc, id, sellerId, true))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> confirmUnpaid(jdbc, id, otherSellerId, false))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        confirmUnpaid(jdbc, id, otherSellerId, true);
        assertThatThrownBy(() -> confirmUnpaid(jdbc, id, otherSellerId, true))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        migrateLegacyFunds(jdbc);
        var reviewed = fundsRepository.findById(id).orElseThrow();
        assertThat(reviewed.getReconciledOwnerId()).isEqualTo(otherSellerId);
        assertThat(reviewed.isHeld()).isTrue();

        var storeId = tx.execute(status -> em.find(Order.class, id).getStoreId());
        jdbc.update("update stores set owner_id=? where id=?", sellerId, storeId);
        assertThatThrownBy(() -> fundsService.releaseIfDue(id, Instant.now()))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED);
        jdbc.update("update stores set owner_id=? where id=?", otherSellerId, storeId);
        fundsService.releaseIfDue(id, Instant.now());
        fundsService.releaseIfDue(id, Instant.now());
        assertThat(fundsRepository.findById(id).orElseThrow().getState())
                .isEqualTo(bank ? OrderFunds.State.PENDING_BANK_TRANSFER : OrderFunds.State.CAPTURED);
        assertThat(balance(sellerId)).isZero();
        assertThat(balance(otherSellerId)).isEqualByComparingTo(bank ? "0" : "10");
        assertThat(jdbc.queryForObject("select count(*) from wallet_transaction where reference_id = ?",
                Integer.class, id.toString())).isEqualTo(bank ? 0 : 1);
    }

    @Test
    void legacyCodNeverAutoPaysAndRemainsVisibleAfterReplay(@Autowired JdbcTemplate jdbc) throws Exception {
        var id = completedCodForReconciliation();
        expireDisputeWindow(id);
        fundsRepository.deleteById(id);
        migrateLegacyFunds(jdbc);
        migrateLegacyFunds(jdbc);
        var funds = fundsRepository.findById(id).orElseThrow();
        assertThat(funds.getState()).isEqualTo(OrderFunds.State.RECONCILIATION_REQUIRED);
        assertThat(funds.getSettledAt()).isNull();
        assertThat(fundsRepository.findDueOrderIds(OrderStatus.COMPLETED, OrderFunds.State.HELD, Instant.now()))
                .doesNotContain(id);
        fundsService.releaseIfDue(id, Instant.now());
        assertThatThrownBy(() -> fundsService.claimSettlement(id, buyerId)).isInstanceOf(AppException.class);
        var balances = fundsRepository.getSellerBalances(sellerId);
        assertThat(balances.getHeldBalance()).isZero();
        assertThat(balances.getPendingSettlementBalance()).isZero();
        assertThat(balance(sellerId)).isZero();
        assertThat(walletTransactions.existsByIdempotencyKey("order-payout:" + id)).isFalse();
        var audit = Files.readString(Path.of("deploy/audit/paid-orders-without-funds.sql"));
        assertThat(jdbc.queryForList(audit)).anyMatch(row -> id.equals(row.get("order_id"))
                && "RECONCILIATION_REQUIRED".equals(row.get("ledger_status")));
    }

    @Test
    void legacyCodRestoresVerifiedRefundWithoutCreditingAgain(@Autowired JdbcTemplate jdbc) throws Exception {
        var id = completedCodForReconciliation();
        approveDispute(openDispute(id));
        var balanceBefore = balance(buyerId);
        assertThat(balanceBefore).isEqualByComparingTo("10");
        fundsRepository.deleteById(id);
        migrateLegacyFunds(jdbc);
        migrateLegacyFunds(jdbc);
        var restored = fundsRepository.findById(id).orElseThrow();
        assertThat(restored.getState()).isEqualTo(OrderFunds.State.REFUNDED);
        assertThat(restored.getSettledAt()).isNotNull();
        assertThat(balance(buyerId)).isEqualByComparingTo(balanceBefore);
        assertThat(jdbc.queryForObject("select count(*) from wallet_transaction where reference_id = ?",
                Integer.class, id.toString())).isEqualTo(1);
    }

    @Test
    void legacyCodDoesNotInferRefundFromOrderStatusAlone(@Autowired JdbcTemplate jdbc) throws Exception {
        var id = completedCodForReconciliation();
        fundsRepository.deleteById(id);
        jdbc.update("update orders set order_status = ? where id = ?", OrderStatus.REFUNDED.ordinal(), id);
        migrateLegacyFunds(jdbc);
        assertThat(fundsRepository.findById(id).orElseThrow().getState())
                .isEqualTo(OrderFunds.State.RECONCILIATION_REQUIRED);
        assertThat(balance(buyerId)).isZero();
    }

    @Test
    void ledgerGuardsRejectOrphansAndInvalidAmountsWithoutReplacingAnExistingHold(
            @Autowired JdbcTemplate jdbc) throws Exception {
        var id = completedCodForReconciliation();
        migrateLegacyFunds(jdbc);
        assertThat(fundsRepository.findById(id).orElseThrow().getState()).isEqualTo(OrderFunds.State.HELD);
        assertThatThrownBy(() -> jdbc.update("update order_funds set order_id = ? where order_id = ?",
                UUID.randomUUID(), id)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        for (int amount : new int[]{-1, 11}) {
            assertThatThrownBy(() -> jdbc.update(
                    "update order_funds set seller_payout_amount = ? where order_id = ?", amount, id))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        }
        assertThat(fundsRepository.findById(id).orElseThrow().getSellerPayoutAmount()).isEqualByComparingTo("10");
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
        authenticate(buyerEmail, "USER");
        var buyerView = disputes.getAllMyDispute().get(0);
        authenticate(sellerEmail, "USER");
        var sellerView = disputes.getAllMyDisputeAsSeller().get(0);
        assertThat(buyerView.refundedAmount()).isEqualByComparingTo("10");
        assertThat(sellerView.refundedAmount()).isEqualByComparingTo(buyerView.refundedAmount());
        assertThat(sellerView.reason()).isEqualTo(buyerView.reason());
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

        assertThat(orders.getPendingPersonalSales(1).content()).isEmpty();
        authenticate(sellerEmail, "USER");
        assertThat(orders.getPendingPersonalSales(1).content()).extracting("id").containsExactly(orderId);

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
        return create(method, ids, voucherCode, null);
    }

    private CheckoutResponse create(PaymentMethod method, List<UUID> ids, String voucherCode, String storeCode) {
        var result = checkoutService.createCheckoutGroup(new CheckoutGroupRequest(
                ids.stream().map(id -> new OrderItemRequest(id, null)).toList(),
                "Checkout test",
                "0901234567",
                "Test address",
                method,
                null,
                voucherCode,
                storeCode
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
