package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.appraisal.assignment.repository.AppraisalAssignmentRepository;
import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.config.CurrentUser;
import com.moldy.moldymarket.offer.repository.OfferRepository;
import com.moldy.moldymarket.order.dto.request.CheckoutGroupRequest;
import com.moldy.moldymarket.order.dto.request.OrderItemRequest;
import com.moldy.moldymarket.order.dto.response.CheckoutResponse;
import com.moldy.moldymarket.order.entity.CheckoutGroup;
import com.moldy.moldymarket.order.mapper.OrderMapper;
import com.moldy.moldymarket.order.repository.CheckoutGroupRepository;
import com.moldy.moldymarket.order.repository.CheckoutVoucherRepository;
import com.moldy.moldymarket.order.repository.OrderRepository;
import com.moldy.moldymarket.payment.dto.response.PaymentResponse;
import com.moldy.moldymarket.payment.enums.PaymentMethod;
import com.moldy.moldymarket.payment.service.PaymentService;
import com.moldy.moldymarket.product.entity.PricingStrategy;
import com.moldy.moldymarket.product.entity.Product;
import com.moldy.moldymarket.product.entity.ProductCondition;
import com.moldy.moldymarket.product.repository.ProductRepository;
import com.moldy.moldymarket.store.entity.Store;
import com.moldy.moldymarket.store.service.SellerAvailabilityGuard;
import com.moldy.moldymarket.store.service.StoreAccessGuard;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.voucher.model.DiscountType;
import com.moldy.moldymarket.voucher.model.Voucher;
import com.moldy.moldymarket.voucher.model.VoucherIssuer;
import com.moldy.moldymarket.voucher.service.VoucherService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Multi-voucher checkout: one platform voucher plus one store voucher per checkout.
 * Validates: Requirements 1.2 (voucher combination and discount sequencing)
 */
@ExtendWith(MockitoExtension.class)
class CheckoutMultiVoucherDiscountTest {
    @Mock AppraisalAssignmentRepository appraisalAssignmentRepository;

    @Mock
    private CheckoutGroupRepository checkoutGroupRepository;
    @Mock
    private OrderRepository orderRepository;
    @Mock
    private ProductRepository productRepository;
    @Mock
    private CurrentUser currentUser;
    @Mock
    private PaymentService paymentService;
    @Mock
    private OrderMapper orderMapper;
    @Mock
    private StoreAccessGuard storeAccessGuard;
    @Mock
    private SellerAvailabilityGuard sellerAvailabilityGuard;
    @Mock
    private ApplicationEventPublisher applicationEventPublisher;
    @Mock
    private VoucherService voucherService;
    @Mock
    private OfferRepository offerRepository;
    @Mock
    private CheckoutVoucherRepository checkoutVoucherRepository;

    @InjectMocks
    private CheckoutGroupService checkoutGroupService;

    private User buyer;
    private UUID buyerId;
    private UUID sellerId;
    private UUID productId;
    private UUID storeId;
    private Product product;

    @BeforeEach
    void setUp() {
        buyerId = UUID.randomUUID();
        sellerId = UUID.randomUUID();
        productId = UUID.randomUUID();
        storeId = UUID.randomUUID();

        buyer = new User();
        buyer.setId(buyerId);

        product = new Product(
                sellerId, storeId, UUID.randomUUID(),
                "Vintage Camera", "Classic 35mm",
                BigDecimal.valueOf(2500000), ProductCondition.LIKE_NEW,
                PricingStrategy.SELLER_SET, List.of("https://example.com/cam.jpg"), Map.of()
        );
        ReflectionTestUtils.setField(product, "id", productId);

        when(currentUser.findCurrentUser()).thenReturn(buyer);
        when(checkoutGroupRepository.save(any())).thenAnswer(invocation -> {
            CheckoutGroup checkout = invocation.getArgument(0);
            ReflectionTestUtils.setField(checkout, "id", UUID.randomUUID());
            return checkout;
        });
        when(productRepository.findByIdForUpdate(productId)).thenReturn(java.util.Optional.of(product));
        when(storeAccessGuard.isStoreMember(storeId, buyerId)).thenReturn(false);
        when(storeAccessGuard.findStoreOwnerId(storeId)).thenReturn(java.util.Optional.of(sellerId));
    }

    private Voucher storeVoucher() {
        Store store = mock(Store.class);
        when(store.getId()).thenReturn(storeId);
        Voucher voucher = new Voucher();
        voucher.setId(UUID.randomUUID());
        voucher.setCode("SHOP50K");
        voucher.setIssuer(VoucherIssuer.STORE);
        voucher.setStore(store);
        voucher.setDiscountType(DiscountType.FIXED);
        voucher.setDiscountValue(BigDecimal.valueOf(50000));
        return voucher;
    }

    private Voucher platformVoucher() {
        Voucher voucher = new Voucher();
        voucher.setId(UUID.randomUUID());
        voucher.setCode("SAVE10");
        voucher.setIssuer(VoucherIssuer.PLATFORM);
        voucher.setDiscountType(DiscountType.PERCENT);
        voucher.setDiscountValue(BigDecimal.valueOf(10));
        return voucher;
    }

    @Test
    @DisplayName("should apply both vouchers: store discount first, then platform on remaining amount")
    void should_applyBothVouchers_withStoreFirst_thenPlatformOnRemaining() {
        when(paymentService.createPayment(any(), eq(PaymentMethod.ONLINE_BANKING)))
                .thenReturn(mock(PaymentResponse.class));

        Voucher store = storeVoucher();
        Voucher platform = platformVoucher();

        when(voucherService.validateAndGet("SHOP50K")).thenReturn(store);
        when(voucherService.validateAndGet("SAVE10")).thenReturn(platform);
        // Store subtotal is 2,500,000; after 50,000 store discount, platform sees 2,450,000.
        when(voucherService.calculateDiscount(store, BigDecimal.valueOf(2500000)))
                .thenReturn(BigDecimal.valueOf(50000));
        when(voucherService.calculateDiscount(platform, BigDecimal.valueOf(2450000)))
                .thenReturn(BigDecimal.valueOf(245000));

        CheckoutGroupRequest request = new CheckoutGroupRequest(
                List.of(new OrderItemRequest(productId, 1)),
                "Nguyen Van A", "0901234567", "123 Le Loi",
                PaymentMethod.ONLINE_BANKING, null,
                "SAVE10", "SHOP50K"
        );

        CheckoutResponse response = checkoutGroupService.createCheckoutGroup(request);

        // Combined discount = 50,000 + 245,000 = 295,000; total = 2,205,000.
        assertThat(response.discountAmount()).isEqualByComparingTo(BigDecimal.valueOf(295000));
        assertThat(response.totalAmount()).isEqualByComparingTo(BigDecimal.valueOf(2205000));

        assertThat(response.platformVoucher()).isNotNull();
        assertThat(response.platformVoucher().code()).isEqualTo("SAVE10");
        assertThat(response.platformVoucher().issuer()).isEqualTo("PLATFORM");
        assertThat(response.platformVoucher().discountAmount()).isEqualByComparingTo(BigDecimal.valueOf(245000));

        assertThat(response.storeVoucher()).isNotNull();
        assertThat(response.storeVoucher().code()).isEqualTo("SHOP50K");
        assertThat(response.storeVoucher().issuer()).isEqualTo("STORE");
        assertThat(response.storeVoucher().discountAmount()).isEqualByComparingTo(BigDecimal.valueOf(50000));

        verify(voucherService).consumeVoucher(store, true);
        verify(voucherService).consumeVoucher(platform, true);
        verify(voucherService).reserveRedemption(eq(platform.getId()), eq(buyerId), any(UUID.class));
        verify(voucherService).reserveRedemption(eq(store.getId()), eq(buyerId), any(UUID.class));
        verify(checkoutVoucherRepository).saveAll(any());
    }

    @Test
    @DisplayName("should reject the same voucher code used as both platform and store voucher")
    void should_rejectSameCodeForBothVoucherTypes() {
        CheckoutGroupRequest request = new CheckoutGroupRequest(
                List.of(new OrderItemRequest(productId, 1)),
                "Nguyen Van A", "0901234567", "123 Le Loi",
                PaymentMethod.COD, null,
                "SAVE10", "save10"
        );

        assertThatThrownBy(() -> checkoutGroupService.createCheckoutGroup(request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_VOUCHER_COMBINATION);
        verify(voucherService, never()).consumeVoucher(any(), anyBoolean());
    }

    @Test
    @DisplayName("should reject platform voucher supplied through the store voucher field")
    void should_rejectIssuerMismatch_when_platformVoucherPassedAsStoreVoucher() {
        Voucher platform = platformVoucher();
        when(voucherService.validateAndGet("SAVE10")).thenReturn(platform);

        CheckoutGroupRequest request = new CheckoutGroupRequest(
                List.of(new OrderItemRequest(productId, 1)),
                "Nguyen Van A", "0901234567", "123 Le Loi",
                PaymentMethod.COD, null,
                null, "SAVE10"
        );

        assertThatThrownBy(() -> checkoutGroupService.createCheckoutGroup(request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.VOUCHER_NOT_APPLICABLE);
        verify(voucherService, never()).consumeVoucher(any(), anyBoolean());
    }
}
