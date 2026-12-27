package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.config.CurrentUser;
import com.moldy.moldymarket.offer.entity.Offer;
import com.moldy.moldymarket.offer.enums.OfferSide;
import com.moldy.moldymarket.offer.enums.OfferStatus;
import com.moldy.moldymarket.offer.repository.OfferRepository;
import com.moldy.moldymarket.order.dto.request.CheckoutGroupRequest;
import com.moldy.moldymarket.order.dto.request.OrderItemRequest;
import com.moldy.moldymarket.order.dto.response.CheckoutResponse;
import com.moldy.moldymarket.order.entity.CheckoutGroup;
import com.moldy.moldymarket.order.event.OrderStatusChangedEvent;
import com.moldy.moldymarket.order.mapper.CheckoutMapper;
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
import com.moldy.moldymarket.product.entity.ProductStatus;
import com.moldy.moldymarket.product.repository.ProductRepository;
import com.moldy.moldymarket.store.service.SellerAvailabilityGuard;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.store.entity.Store;
import com.moldy.moldymarket.store.service.StoreAccessGuard;
import com.moldy.moldymarket.voucher.model.DiscountType;
import com.moldy.moldymarket.voucher.model.Voucher;
import com.moldy.moldymarket.voucher.model.VoucherIssuer;
import com.moldy.moldymarket.voucher.service.VoucherService;
import jakarta.validation.Validation;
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
import java.time.Instant;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CheckoutGroupServiceTest {

    @Mock
    private CheckoutGroupRepository checkoutGroupRepository;

    @Mock
    private CheckoutVoucherRepository checkoutVoucherRepository;

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private ProductRepository productRepository;

    @Mock
    private CurrentUser currentUser;

    @Mock
    private CheckoutMapper checkoutMapper;

    @Mock
    private PaymentService paymentService;

    @Mock
    private OfferRepository offerRepository;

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
    private com.moldy.moldymarket.appraisal.assignment.repository.AppraisalAssignmentRepository appraisalAssignmentRepository;

    @InjectMocks
    private CheckoutGroupService checkoutGroupService;

    private User buyer;
    private UUID buyerId;
    private UUID sellerId;
    private UUID productId;
    private Product product;

    @BeforeEach
    void setUp() {
        buyerId = UUID.randomUUID();
        sellerId = UUID.randomUUID();
        productId = UUID.randomUUID();

        buyer = new User();
        buyer.setId(buyerId);

        product = new Product(
                sellerId, null, UUID.randomUUID(),
                "Vintage Camera", "Classic 35mm",
                BigDecimal.valueOf(2500000), ProductCondition.LIKE_NEW,
                PricingStrategy.SELLER_SET, List.of("https://example.com/cam.jpg"), Map.of()
        );
        ReflectionTestUtils.setField(product, "id", productId);
    }

    @Test
    @DisplayName("should create checkout group successfully and return CheckoutResponse")
    void should_createCheckoutGroup_when_valid() {
        // Arrange
        when(currentUser.findCurrentUser()).thenReturn(buyer);
        when(checkoutGroupRepository.save(any())).thenAnswer(invocation -> {
            CheckoutGroup checkout = invocation.getArgument(0);
            ReflectionTestUtils.setField(checkout, "id", UUID.randomUUID());
            return checkout;
        });

        OrderItemRequest itemRequest = new OrderItemRequest(productId, 1);
        CheckoutGroupRequest request = new CheckoutGroupRequest(
                List.of(itemRequest), "Nguyen Van A", "0901234567",
                "123 Le Loi, Q1, HCMC", PaymentMethod.ONLINE_BANKING, "Fragile"
        );

        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.of(product));
        when(paymentService.createPayment(any(), eq(PaymentMethod.ONLINE_BANKING)))
                .thenReturn(mock(PaymentResponse.class));

        // Act
        CheckoutResponse response = checkoutGroupService.createCheckoutGroup(request);

        // Assert
        assertThat(response).isNotNull();
        assertThat(response.totalAmount()).isEqualByComparingTo(BigDecimal.valueOf(2500000));
        verify(checkoutGroupRepository).save(any(CheckoutGroup.class));
        verify(orderRepository).saveAll(anyList());
        verify(applicationEventPublisher).publishEvent(any(OrderStatusChangedEvent.class));
        verify(paymentService).createPayment(any(), eq(PaymentMethod.ONLINE_BANKING));
    }

    @Test
    @DisplayName("should throw INVALID_ORDER_ITEMS when item quantity is null or <= 0")
    void should_throwInvalidOrderItems_when_quantityZeroOrNegative() {
        // Arrange
        when(currentUser.findCurrentUser()).thenReturn(buyer);
        OrderItemRequest itemRequest = new OrderItemRequest(productId, 0);
        CheckoutGroupRequest request = new CheckoutGroupRequest(
                List.of(itemRequest), "Buyer", "0901234567", "Address", PaymentMethod.COD, null
        );

        // Act & Assert
        assertThatThrownBy(() -> checkoutGroupService.createCheckoutGroup(request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_ORDER_ITEMS);

        verify(checkoutGroupRepository, never()).save(any());
    }

    @Test
    @DisplayName("should throw DUPLICATE_PRODUCT when request contains duplicate product id")
    void should_throwDuplicateProduct_when_productIdRepeated() {
        // Arrange
        when(currentUser.findCurrentUser()).thenReturn(buyer);
        OrderItemRequest item1 = new OrderItemRequest(productId, 1);
        OrderItemRequest item2 = new OrderItemRequest(productId, 1);
        CheckoutGroupRequest request = new CheckoutGroupRequest(
                List.of(item1, item2), "Buyer", "0901234567", "Address", PaymentMethod.COD, null
        );

        // Act & Assert
        assertThatThrownBy(() -> checkoutGroupService.createCheckoutGroup(request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.DUPLICATE_PRODUCT);
    }

    @Test
    @DisplayName("should throw PRODUCT_NOT_FOUND when database returns fewer products than requested")
    void should_throwProductNotFound_when_productMissingInDb() {
        // Arrange
        when(currentUser.findCurrentUser()).thenReturn(buyer);
        OrderItemRequest item = new OrderItemRequest(productId, 1);
        CheckoutGroupRequest request = new CheckoutGroupRequest(
                List.of(item), "Buyer", "0901234567", "Address", PaymentMethod.COD, null
        );

        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.empty());

        // Act & Assert
        assertThatThrownBy(() -> checkoutGroupService.createCheckoutGroup(request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PRODUCT_NOT_FOUND);
    }

    @Test
    @DisplayName("should throw PRODUCT_NOT_ACTIVE when product is HIDDEN, SOLD or DELETED")
    void should_throwProductNotActive_when_productStatusNotActive() {
        // Arrange
        when(currentUser.findCurrentUser()).thenReturn(buyer);
        product.changeStatus(ProductStatus.HIDDEN);

        OrderItemRequest item = new OrderItemRequest(productId, 1);
        CheckoutGroupRequest request = new CheckoutGroupRequest(
                List.of(item), "Buyer", "0901234567", "Address", PaymentMethod.COD, null
        );

        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.of(product));

        // Act & Assert
        assertThatThrownBy(() -> checkoutGroupService.createCheckoutGroup(request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PRODUCT_NOT_ACTIVE);
    }

    @Test
    @DisplayName("should throw NOT_ALLOWED_ACCESS_CHECKOUT_GROUP when user is not checkout buyer")
    void should_throwAccessDenied_when_gettingCheckoutBelongingToAnother() {
        // Arrange
        UUID otherUserId = UUID.randomUUID();
        when(currentUser.findCurrentUser()).thenReturn(buyer);

        UUID checkoutId = UUID.randomUUID();
        CheckoutGroup checkoutGroup = CheckoutGroup.builder()
                .buyerId(otherUserId)
                .build();
        ReflectionTestUtils.setField(checkoutGroup, "id", checkoutId);

        when(checkoutGroupRepository.findById(checkoutId)).thenReturn(Optional.of(checkoutGroup));

        // Act & Assert
        assertThatThrownBy(() -> checkoutGroupService.getCheckoutById(checkoutId))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.NOT_ALLOWED_ACCESS_CHECKOUT_GROUP);
    }

    @Test
    void rejectsQuantityGreaterThanOneBeforeLoadingProducts() {
        when(currentUser.findCurrentUser()).thenReturn(buyer);
        CheckoutGroupRequest request = checkoutRequest(2);

        assertThatThrownBy(() -> checkoutGroupService.createCheckoutGroup(request))
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_ORDER_ITEMS);
        verifyNoInteractions(productRepository, checkoutGroupRepository, orderRepository, paymentService);
    }

    @Test
    void validatesExactlyOneItemAtTheRequestBoundary() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertThat(validator.validate(new OrderItemRequest(productId, 1))).isEmpty();
            assertThat(new OrderItemRequest(productId, null).quantity()).isEqualTo(1);
            for (Integer quantity : Arrays.asList(0, 2, 100)) {
                assertThat(validator.validate(new OrderItemRequest(productId, quantity)))
                        .anyMatch(violation -> violation.getPropertyPath().toString().equals("quantity"));
            }
        }
    }

    @Test
    void rejectsBuyingOwnProductBeforeCreatingCheckout() {
        ReflectionTestUtils.setField(product, "sellerId", buyerId);
        assertOwnProductRejected();
    }

    @Test
    void rejectsBuyingFromAnyStoreWhereBuyerIsAMember() {
        UUID storeId = UUID.randomUUID();
        ReflectionTestUtils.setField(product, "storeId", storeId);
        when(storeAccessGuard.isStoreMember(storeId, buyerId)).thenReturn(true);
        assertOwnProductRejected();
        verify(storeAccessGuard).isStoreMember(storeId, buyerId);
    }

    private void assertOwnProductRejected() {
        when(currentUser.findCurrentUser()).thenReturn(buyer);
        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.of(product));

        assertThatThrownBy(() -> checkoutGroupService.createCheckoutGroup(checkoutRequest(1)))
                .isInstanceOfSatisfying(AppException.class,
                        exception -> assertThat(exception.getErrorCode().name()).isEqualTo("CHECKOUT_OWN_PRODUCT"));
        verifyNoInteractions(checkoutGroupRepository, orderRepository, paymentService);
    }

    @Test
    @DisplayName("should apply platform voucher, discount totalAmount, and reserve voucher for online payment")
    void should_applyPlatformVoucher_when_validCodeProvided() {
        when(currentUser.findCurrentUser()).thenReturn(buyer);
        when(checkoutGroupRepository.save(any())).thenAnswer(invocation -> {
            CheckoutGroup checkout = invocation.getArgument(0);
            ReflectionTestUtils.setField(checkout, "id", UUID.randomUUID());
            return checkout;
        });
        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.of(product));
        when(paymentService.createPayment(any(), eq(PaymentMethod.ONLINE_BANKING)))
                .thenReturn(mock(PaymentResponse.class));

        Voucher voucher = new Voucher();
        voucher.setId(UUID.randomUUID());
        voucher.setCode("SAVE10");
        voucher.setIssuer(VoucherIssuer.PLATFORM);
        voucher.setDiscountType(DiscountType.PERCENT);
        voucher.setDiscountValue(BigDecimal.valueOf(10));

        when(voucherService.validateAndGet("SAVE10")).thenReturn(voucher);
        when(voucherService.calculateDiscount(voucher, BigDecimal.valueOf(2500000)))
                .thenReturn(BigDecimal.valueOf(250000));

        CheckoutGroupRequest request = new CheckoutGroupRequest(
                List.of(new OrderItemRequest(productId, 1)),
                "Nguyen Van A", "0901234567", "123 Le Loi",
                PaymentMethod.ONLINE_BANKING, null, "SAVE10", null
        );

        CheckoutResponse response = checkoutGroupService.createCheckoutGroup(request);

        assertThat(response.discountAmount()).isEqualByComparingTo(BigDecimal.valueOf(250000));
        assertThat(response.totalAmount()).isEqualByComparingTo(BigDecimal.valueOf(2250000));
        assertThat(response.voucherCode()).isEqualTo("SAVE10");
        verify(voucherService).consumeVoucher(voucher, true);
    }

    @Test
    @DisplayName("should apply store voucher to matching store order and consume immediately for COD")
    void should_applyStoreVoucher_when_matchingStoreOrder() {
        UUID storeId = UUID.randomUUID();
        ReflectionTestUtils.setField(product, "storeId", storeId);
        when(storeAccessGuard.isStoreMember(storeId, buyerId)).thenReturn(false);
        when(storeAccessGuard.findStoreOwnerId(storeId)).thenReturn(Optional.of(product.getSellerId()));
        when(currentUser.findCurrentUser()).thenReturn(buyer);
        when(checkoutGroupRepository.save(any())).thenAnswer(invocation -> {
            CheckoutGroup checkout = invocation.getArgument(0);
            ReflectionTestUtils.setField(checkout, "id", UUID.randomUUID());
            return checkout;
        });
        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.of(product));
        when(paymentService.createPayment(any(), eq(PaymentMethod.COD)))
                .thenReturn(mock(PaymentResponse.class));

        Store store = mock(Store.class);
        when(store.getId()).thenReturn(storeId);
        Voucher voucher = new Voucher();
        voucher.setId(UUID.randomUUID());
        voucher.setCode("SHOP50K");
        voucher.setIssuer(VoucherIssuer.STORE);
        voucher.setStore(store);
        voucher.setDiscountType(DiscountType.FIXED);
        voucher.setDiscountValue(BigDecimal.valueOf(50000));

        when(voucherService.validateAndGet("SHOP50K")).thenReturn(voucher);
        when(voucherService.calculateDiscount(voucher, BigDecimal.valueOf(2500000)))
                .thenReturn(BigDecimal.valueOf(50000));

        CheckoutGroupRequest request = new CheckoutGroupRequest(
                List.of(new OrderItemRequest(productId, 1)),
                "Nguyen Van A", "0901234567", "123 Le Loi",
                PaymentMethod.COD, null, null, "SHOP50K"
        );

        CheckoutResponse response = checkoutGroupService.createCheckoutGroup(request);

        assertThat(response.discountAmount()).isEqualByComparingTo(BigDecimal.valueOf(50000));
        assertThat(response.totalAmount()).isEqualByComparingTo(BigDecimal.valueOf(2450000));
        verify(voucherService).consumeVoucher(voucher, false);
    }

    @Test
    @DisplayName("should throw VOUCHER_STORE_MISMATCH when store voucher does not match any order store")
    void should_throwStoreMismatch_when_storeVoucherForOtherStore() {
        when(currentUser.findCurrentUser()).thenReturn(buyer);
        when(checkoutGroupRepository.save(any())).thenAnswer(invocation -> {
            CheckoutGroup checkout = invocation.getArgument(0);
            ReflectionTestUtils.setField(checkout, "id", UUID.randomUUID());
            return checkout;
        });
        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.of(product));

        Store otherStore = mock(Store.class);
        when(otherStore.getId()).thenReturn(UUID.randomUUID());
        Voucher voucher = new Voucher();
        voucher.setId(UUID.randomUUID());
        voucher.setCode("OTHERSHOP");
        voucher.setIssuer(VoucherIssuer.STORE);
        voucher.setStore(otherStore);

        when(voucherService.validateAndGet("OTHERSHOP")).thenReturn(voucher);

        CheckoutGroupRequest request = new CheckoutGroupRequest(
                List.of(new OrderItemRequest(productId, 1)),
                "Nguyen Van A", "0901234567", "123 Le Loi",
                PaymentMethod.COD, null, null, "OTHERSHOP"
        );

        assertThatThrownBy(() -> checkoutGroupService.createCheckoutGroup(request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.VOUCHER_STORE_MISMATCH);
        verify(voucherService, never()).consumeVoucher(any(), anyBoolean());
    }

    @Test
    @DisplayName("should use accepted offer price and link checkout group when valid offer exists")
    void should_useAcceptedOfferPriceAndLinkCheckoutGroup_when_validOfferExists() {
        UUID checkoutId = UUID.randomUUID();
        when(currentUser.findCurrentUser()).thenReturn(buyer);
        when(checkoutGroupRepository.save(any())).thenAnswer(invocation -> {
            CheckoutGroup checkout = invocation.getArgument(0);
            ReflectionTestUtils.setField(checkout, "id", checkoutId);
            return checkout;
        });
        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.of(product));

        Offer acceptedOffer = Offer.builder()
                .productId(productId)
                .buyerId(buyer.getId())
                .sellerId(product.getSellerId())
                .storeId(product.getStoreId())
                .originalPrice(BigDecimal.valueOf(2500000))
                .price(BigDecimal.valueOf(2000000))
                .side(OfferSide.BUYER)
                .negotiationId(UUID.randomUUID())
                .expiresAt(Instant.now().plusSeconds(3600))
                .build();
        acceptedOffer.accept(OfferSide.SELLER, Instant.now(), Instant.now().plusSeconds(3600));

        when(offerRepository.findFirstByBuyerIdAndProductIdAndStatusAndCheckoutGroupIdIsNullAndAcceptedExpiresAtAfter(
                eq(buyer.getId()), eq(productId), eq(OfferStatus.ACCEPTED), any(Instant.class)))
                .thenReturn(Optional.of(acceptedOffer));

        CheckoutGroupRequest request = new CheckoutGroupRequest(
                List.of(new OrderItemRequest(productId, 1)),
                "Nguyen Van A", "0901234567", "123 Le Loi",
                PaymentMethod.COD, null, null, null
        );

        CheckoutResponse response = checkoutGroupService.createCheckoutGroup(request);

        assertThat(response.totalAmount()).isEqualByComparingTo(BigDecimal.valueOf(2000000));
        assertThat(acceptedOffer.getCheckoutGroupId()).isEqualTo(checkoutId);
    }

    @Test
    @DisplayName("should reject voucher stacking when checkout uses an accepted offer")
    void should_rejectVoucher_when_acceptedOfferApplies() {
        UUID checkoutId = UUID.randomUUID();
        when(currentUser.findCurrentUser()).thenReturn(buyer);
        when(checkoutGroupRepository.save(any())).thenAnswer(invocation -> {
            CheckoutGroup checkout = invocation.getArgument(0);
            ReflectionTestUtils.setField(checkout, "id", checkoutId);
            return checkout;
        });
        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.of(product));

        Offer acceptedOffer = Offer.builder()
                .productId(productId)
                .buyerId(buyer.getId())
                .sellerId(product.getSellerId())
                .storeId(product.getStoreId())
                .originalPrice(BigDecimal.valueOf(2500000))
                .price(BigDecimal.valueOf(2000000))
                .side(OfferSide.BUYER)
                .negotiationId(UUID.randomUUID())
                .expiresAt(Instant.now().plusSeconds(3600))
                .build();
        acceptedOffer.accept(OfferSide.SELLER, Instant.now(), Instant.now().plusSeconds(3600));

        when(offerRepository.findFirstByBuyerIdAndProductIdAndStatusAndCheckoutGroupIdIsNullAndAcceptedExpiresAtAfter(
                eq(buyer.getId()), eq(productId), eq(OfferStatus.ACCEPTED), any(Instant.class)))
                .thenReturn(Optional.of(acceptedOffer));

        CheckoutGroupRequest request = new CheckoutGroupRequest(
                List.of(new OrderItemRequest(productId, 1)),
                "Nguyen Van A", "0901234567", "123 Le Loi",
                PaymentMethod.COD, null, "SAVE10", null
        );

        assertThatThrownBy(() -> checkoutGroupService.createCheckoutGroup(request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.OFFER_VOUCHER_NOT_ALLOWED);
        verify(voucherService, never()).consumeVoucher(any(), anyBoolean());
    }

    @Test
    @DisplayName("should assign store owner as order sellerId when store product has legacy staff sellerId")
    void should_assignStoreOwnerAsOrderSeller_when_storeProductHasStaffSellerId() {
        UUID checkoutId = UUID.randomUUID();
        UUID storeId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();

        Product staffPostedStoreProduct = new Product(
                staffId, storeId, UUID.randomUUID(), "Store Phone", "desc",
                BigDecimal.valueOf(3000000), ProductCondition.USED,
                PricingStrategy.SELLER_SET, List.of(), Map.of()
        );
        ReflectionTestUtils.setField(staffPostedStoreProduct, "id", productId);

        when(currentUser.findCurrentUser()).thenReturn(buyer);
        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.of(staffPostedStoreProduct));
        when(storeAccessGuard.isStoreMember(storeId, buyerId)).thenReturn(false);
        when(storeAccessGuard.findStoreOwnerId(storeId)).thenReturn(Optional.of(ownerId));
        when(checkoutGroupRepository.save(any())).thenAnswer(invocation -> {
            CheckoutGroup checkout = invocation.getArgument(0);
            ReflectionTestUtils.setField(checkout, "id", checkoutId);
            return checkout;
        });
        when(paymentService.createPayment(checkoutId, PaymentMethod.COD)).thenReturn(mock(PaymentResponse.class));

        checkoutGroupService.createCheckoutGroup(checkoutRequest(1));

        var orderListCaptor = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(orderRepository).saveAll(orderListCaptor.capture());
        List<?> savedOrders = orderListCaptor.getValue();
        assertThat(savedOrders).hasSize(1);
        com.moldy.moldymarket.order.entity.Order savedOrder =
                (com.moldy.moldymarket.order.entity.Order) savedOrders.get(0);
        assertThat(savedOrder.getSellerId()).isEqualTo(ownerId);
        assertThat(savedOrder.getStoreId()).isEqualTo(storeId);
    }

    private CheckoutGroupRequest checkoutRequest(int quantity) {
        return new CheckoutGroupRequest(List.of(new OrderItemRequest(productId, quantity)),
                "Buyer", "0901234567", "Address", PaymentMethod.COD, null);
    }
}
