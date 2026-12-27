package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.config.CurrentUser;
import com.moldy.moldymarket.offer.entity.Offer;
import com.moldy.moldymarket.offer.enums.OfferStatus;
import com.moldy.moldymarket.offer.repository.OfferRepository;
import com.moldy.moldymarket.order.domain.OrderGroupKey;
import com.moldy.moldymarket.order.dto.request.CheckoutGroupRequest;
import com.moldy.moldymarket.order.dto.response.CheckoutResponse;
import com.moldy.moldymarket.order.dto.response.OrderSummaryResponse;
import com.moldy.moldymarket.order.entity.CheckoutGroup;
import com.moldy.moldymarket.order.entity.CheckoutVoucher;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.entity.OrderItem;
import com.moldy.moldymarket.order.enums.CheckoutGroupStatus;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.event.OrderStatusChangedEvent;
import com.moldy.moldymarket.order.mapper.CheckoutMapper;
import com.moldy.moldymarket.order.mapper.OrderMapper;
import com.moldy.moldymarket.order.repository.CheckoutGroupRepository;
import com.moldy.moldymarket.order.repository.CheckoutVoucherRepository;
import com.moldy.moldymarket.order.repository.OrderRepository;
import com.moldy.moldymarket.payment.dto.response.PaymentResponse;
import com.moldy.moldymarket.payment.enums.PaymentMethod;
import com.moldy.moldymarket.payment.service.PaymentService;
import com.moldy.moldymarket.product.entity.Product;
import com.moldy.moldymarket.product.entity.ProductStatus;
import com.moldy.moldymarket.product.repository.ProductRepository;
import com.moldy.moldymarket.store.service.SellerAvailabilityGuard;
import com.moldy.moldymarket.store.service.StoreAccessGuard;
import com.moldy.moldymarket.appraisal.assignment.repository.AppraisalAssignmentRepository;
import com.moldy.moldymarket.voucher.model.Voucher;
import com.moldy.moldymarket.voucher.model.VoucherIssuer;
import com.moldy.moldymarket.voucher.service.VoucherService;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;
import static com.moldy.moldymarket.common.utils.CodeGenerator.generate;


@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class CheckoutGroupService {

    CheckoutGroupRepository checkoutGroupRepository;
    OrderRepository orderRepository;
    ProductRepository productRepository;
    CurrentUser currentUser;
    PaymentService paymentService;
    OrderMapper orderMapper;
    StoreAccessGuard storeAccessGuard;
    SellerAvailabilityGuard sellerAvailabilityGuard;
    ApplicationEventPublisher applicationEventPublisher;
    VoucherService voucherService;
    OfferRepository offerRepository;
    CheckoutVoucherRepository checkoutVoucherRepository;
    AppraisalAssignmentRepository appraisalAssignmentRepository;

    @Transactional
    public CheckoutResponse createCheckoutGroup(CheckoutGroupRequest request){
        var user = currentUser.findCurrentUser(); //get current user
        Instant now = Instant.now();

        //map request item to order items
        //duplicate product and increase quantity
//        Map<UUID, Integer> requestedItems = request.orderItems()
//                .stream()
//                .collect(Collectors.toMap(
//                        OrderItemRequest::productId,
//                        OrderItemRequest::quantity,
//                        Integer::sum
//                ));
        Map<UUID, Integer> requestedItems = new HashMap<>();
        for(var item : request.orderItems()){
            if(item.productId() == null || item.quantity() == null || item.quantity() != 1)
                throw new AppException(ErrorCode.INVALID_ORDER_ITEMS);

            if(requestedItems.putIfAbsent(item.productId(), 1) != null){
                throw new AppException(ErrorCode.DUPLICATE_PRODUCT);
            }
        }


        List<Product> products = new ArrayList<>();
        // Lock in the same order for every buyer before reading status, price or reservation.
        for (UUID productId : requestedItems.keySet().stream().sorted().toList()) {
            products.add(productRepository.findByIdForUpdate(productId)
                    .orElseThrow(() -> new AppException(ErrorCode.PRODUCT_NOT_FOUND)));
        }

        //validate products
        for (var product : products) {
            if (product.getStatus() != ProductStatus.ACTIVE) {
                throw new AppException(ErrorCode.PRODUCT_NOT_ACTIVE);
            }

            sellerAvailabilityGuard.assertAvailable(product);

            if (product.isReservedAt(now)) {
                throw new AppException(ErrorCode.PRODUCT_RESERVED);
            }

            if (product.getSellerId() == null) {
                throw new AppException(ErrorCode.INVALID_PRODUCT);
            }

            boolean isSeller = product.getSellerId().equals(user.getId());

            boolean isStoreMember = product.getStoreId() != null
                    && storeAccessGuard.isStoreMember(
                            product.getStoreId(),
                            user.getId()
            );

            if (isSeller || isStoreMember) {
                throw new AppException(ErrorCode.CHECKOUT_OWN_PRODUCT);
            }
        }

        // Business rule: Appraisers cannot purchase products they have appraised.
        // appraisalAssignmentRepository.appraiserId stores the user's ID (not the Appraiser profile ID).
        // A single batch query covers all requested products — no N+1.
        Set<UUID> productIds = products.stream().map(Product::getId).collect(Collectors.toSet());
        if (appraisalAssignmentRepository.existsActiveAppraisalForProducts(user.getId(), productIds)) {
            throw new AppException(ErrorCode.APPRAISER_CANNOT_BUY_APPRAISED_PRODUCT);
        }

        Map<UUID, UUID> storeOwnerIds = new HashMap<>();
        for (Product product : products) {
            UUID storeId = product.getStoreId();
            if (storeId != null && !storeOwnerIds.containsKey(storeId)) {
                UUID ownerId = storeAccessGuard.findStoreOwnerId(storeId)
                        .orElseThrow(() -> new AppException(ErrorCode.SELLER_UNAVAILABLE));
                storeOwnerIds.put(storeId, ownerId);
            }
        }

        Map<OrderGroupKey, List<Product>> groupedProducts = products.stream()
                .collect(Collectors.groupingBy(
                        product -> new OrderGroupKey(
                                product.getStoreId() != null
                                        ? storeOwnerIds.get(product.getStoreId())
                                        : product.getSellerId(),
                                product.getStoreId())
                ));
        //expired at
        Instant expiredAt = null;
        if(request.method() == PaymentMethod.ONLINE_BANKING) expiredAt = now.plus(15, ChronoUnit.MINUTES);

        //create CheckoutGroup
        CheckoutGroup checkoutGroup = CheckoutGroup.builder()
                .buyerId(user.getId())
                .totalAmount(BigDecimal.ZERO)
                //.platformDiscount(request.platformVoucherId())
                .expiredAt(expiredAt)
                .build();

        if (request.method() == PaymentMethod.COD) checkoutGroup.setStatus(CheckoutGroupStatus.PAY_ON_DELIVERY);
        checkoutGroupRepository.save(checkoutGroup);

        Map<UUID, Offer> acceptedOffersByProductId = new HashMap<>();
        for (Product product : products) {
            offerRepository.findFirstByBuyerIdAndProductIdAndStatusAndCheckoutGroupIdIsNullAndAcceptedExpiresAtAfter(
                    user.getId(), product.getId(), OfferStatus.ACCEPTED, now)
                    .ifPresent(offer -> {
                        offer.linkCheckoutGroup(checkoutGroup.getId(), now);
                        acceptedOffersByProductId.put(product.getId(), offer);
                    });
        }

        for (Product product : products) {
            product.reserveForCheckout(checkoutGroup.getId(), expiredAt, now);
        }

        //create orders
        List<Order> orders = new ArrayList<>();
        for(var entry : groupedProducts.entrySet()){
            Order order = createOrder(
                    checkoutGroup,
                    user.getId(),
                    entry.getKey(),
                    entry.getValue(),
                    requestedItems,
                    request,
                    acceptedOffersByProductId
            );

            checkoutGroup.addOrder(order);
            orders.add(order);
        }

        boolean hasVoucher = VoucherCombinationResolver.hasAnyVoucher(
                request.platformVoucherCode(), request.storeVoucherCode());
        if (hasVoucher && !acceptedOffersByProductId.isEmpty()) {
            throw new AppException(ErrorCode.OFFER_VOUCHER_NOT_ALLOWED);
        }

        List<CheckoutVoucher> appliedVouchers = applyVouchers(checkoutGroup, orders, request);
        BigDecimal appliedDiscount = appliedVouchers.stream()
                .map(CheckoutVoucher::getDiscountAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        //calculate checkout total from orders
        BigDecimal checkoutTotal = orders.stream().map(Order::getTotalAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (checkoutTotal.signum() == 0 && request.method() == PaymentMethod.ONLINE_BANKING) {
            throw new AppException(ErrorCode.INVALID_ORDER_AMOUNT);
        }

        checkoutGroup.setTotalAmount(checkoutTotal);
        checkoutGroup.setDiscountAmount(appliedDiscount);
        checkoutGroup.setOrders(orders);

        orderRepository.saveAll(orders);
        orders.forEach(order -> applicationEventPublisher.publishEvent(new OrderStatusChangedEvent(
                order.getId(), order.getBuyerId(), order.getSellerId(), order.getBuyerId(), null, order.getStatus())));

        List<OrderSummaryResponse> orderSummaries = orders.stream().map(orderMapper::toSummary).toList();

        //create payment
        PaymentResponse paymentResponse = paymentService.createPayment(checkoutGroup.getId(), request.method());

        return CheckoutResponse.builder()
                .id(checkoutGroup.getId())
                .totalAmount(checkoutTotal)
                .discountAmount(appliedDiscount)
                .voucherCode(checkoutGroup.getVoucherCode())
                .expiredAt(expiredAt)
                .orders(orderSummaries)
                .status(checkoutGroup.getStatus())
                .paymentResponse(paymentResponse)
                .platformVoucher(findApplied(appliedVouchers, VoucherIssuer.PLATFORM))
                .storeVoucher(findApplied(appliedVouchers, VoucherIssuer.STORE))
                .build();
    }

    @Transactional(readOnly = true)
    public CheckoutResponse getCheckoutById(UUID id){
        var user = currentUser.findCurrentUser();
        var checkoutGroup = checkoutGroupRepository.findById(id)
                .orElseThrow(() -> new AppException(ErrorCode.CHECKOUT_GROUP_NOT_EXISTED));

        if(!user.getId().equals(checkoutGroup.getBuyerId())) throw new AppException(ErrorCode.NOT_ALLOWED_ACCESS_CHECKOUT_GROUP);

        PaymentResponse paymentResponse = paymentService.getPaymentByCheckoutGroupId(id);
        List<CheckoutVoucher> applied = checkoutVoucherRepository.findAllByCheckoutGroupId(id);
        var platform = findApplied(applied, VoucherIssuer.PLATFORM);
        var store = findApplied(applied, VoucherIssuer.STORE);
        var discount = Objects.requireNonNullElse(checkoutGroup.getDiscountAmount(), BigDecimal.ZERO);
        var code = checkoutGroup.getVoucherCode();
        // COD totals change on cancellation. Keep the original snapshots for reconciliation.
        if (paymentResponse.method() == PaymentMethod.COD && !applied.isEmpty()
                && checkoutGroup.getOrders().stream().anyMatch(o -> o.getStatus() == OrderStatus.CANCELLED)) {
            var payable = checkoutGroup.getOrders().stream().filter(o -> o.getStatus() != OrderStatus.CANCELLED).toList();
            var platformAmount = payable.stream().map(Order::getPlatformDiscount).filter(Objects::nonNull)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            var storeAmount = payable.stream().map(Order::getShopDiscount).reduce(BigDecimal.ZERO, BigDecimal::add);
            platform = payable.isEmpty() ? null : withAmount(platform, platformAmount);
            store = storeAmount.signum() == 0 ? null : withAmount(store, storeAmount);
            discount = platformAmount.add(storeAmount);
            code = platform != null ? platform.code() : store == null ? null : store.code();
        }
        return CheckoutResponse.builder()
                .id(checkoutGroup.getId())
                .totalAmount(checkoutGroup.getTotalAmount())
                .discountAmount(discount)
                .voucherCode(code)
                .expiredAt(checkoutGroup.getExpiredAt())
                .orders(checkoutGroup.getOrders().stream()
                        .map(orderMapper::toSummary).toList())
                .status(checkoutGroup.getStatus())
                .paymentResponse(paymentResponse)
                .platformVoucher(platform)
                .storeVoucher(store)
                .build();
    }

    private CheckoutResponse.AppliedVoucher withAmount(CheckoutResponse.AppliedVoucher voucher, BigDecimal amount) {
        return voucher == null ? null : new CheckoutResponse.AppliedVoucher(
                voucher.code(), voucher.voucherId(), voucher.issuer(), amount);
    }

    /**
     * Resolves, validates, and applies up to one platform voucher and one store voucher.
     * Store voucher is calculated first (on its store's subtotal); the platform voucher
     * is calculated on the remaining eligible amount afterwards. Both are reserved atomically.
     */
    private List<CheckoutVoucher> applyVouchers(CheckoutGroup checkoutGroup, List<Order> orders, CheckoutGroupRequest request) {
        VoucherCombinationResolver.validateCombination(
                request.platformVoucherCode(), request.storeVoucherCode());

        String platformCode = request.platformVoucherCode() == null ? null : request.platformVoucherCode().trim();
        String storeCode = request.storeVoucherCode() == null ? null : request.storeVoucherCode().trim();

        checkoutGroup.setPlatformDiscount(BigDecimal.ZERO);

        Voucher storeVoucher = null;
        BigDecimal storeDiscount = BigDecimal.ZERO;
        if (notBlank(storeCode)) {
            storeVoucher = voucherService.validateAndGet(storeCode);
            if (storeVoucher.getIssuer() != VoucherIssuer.STORE || storeVoucher.getStore() == null) {
                throw new AppException(ErrorCode.VOUCHER_NOT_APPLICABLE,
                        "Store voucher expected but a non-store voucher was provided");
            }
            UUID voucherStoreId = storeVoucher.getStore().getId();
            List<Order> storeOrders = orders.stream()
                    .filter(order -> voucherStoreId.equals(order.getStoreId()))
                    .toList();
            if (storeOrders.isEmpty()) {
                throw new AppException(ErrorCode.VOUCHER_STORE_MISMATCH,
                        "The store voucher's store is not part of this checkout");
            }
            BigDecimal storeSubtotal = storeOrders.stream()
                    .map(Order::getTotalAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
            storeDiscount = voucherService.calculateDiscount(storeVoucher, storeSubtotal)
                    .setScale(0, RoundingMode.DOWN);
            distributeDiscount(storeOrders, storeDiscount, false);
        }

        Voucher platformVoucher = null;
        BigDecimal platformDiscount = BigDecimal.ZERO;
        if (notBlank(platformCode)) {
            platformVoucher = voucherService.validateAndGet(platformCode);
            if (platformVoucher.getIssuer() != VoucherIssuer.PLATFORM || platformVoucher.getStore() != null) {
                throw new AppException(ErrorCode.VOUCHER_NOT_APPLICABLE,
                        "Platform voucher expected but a store voucher was provided");
            }
            // Platform voucher applies to the remaining eligible amount (after store discount).
            BigDecimal remainingEligible = orders.stream()
                    .map(Order::getTotalAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
            platformDiscount = voucherService.calculateDiscount(platformVoucher, remainingEligible)
                    .setScale(0, RoundingMode.DOWN);
            distributeDiscount(orders, platformDiscount, true);
        }

        if (storeVoucher == null && platformVoucher == null) {
            return List.of();
        }

        boolean reserveForOnline = request.method() == PaymentMethod.ONLINE_BANKING;
        List<CheckoutVoucher> applied = new ArrayList<>();
        if (storeVoucher != null) {
            voucherService.consumeVoucher(storeVoucher, reserveForOnline);
            applied.add(new CheckoutVoucher(checkoutGroup.getId(), storeVoucher.getId(),
                    storeVoucher.getCode(), VoucherIssuer.STORE, storeDiscount));
        }
        if (platformVoucher != null) {
            voucherService.consumeVoucher(platformVoucher, reserveForOnline);
            applied.add(new CheckoutVoucher(checkoutGroup.getId(), platformVoucher.getId(),
                    platformVoucher.getCode(), VoucherIssuer.PLATFORM, platformDiscount));
        }
        checkoutGroupRepository.flush();
        for (CheckoutVoucher appliedVoucher : applied) {
            voucherService.reserveRedemption(appliedVoucher.getVoucherId(),
                    checkoutGroup.getBuyerId(), checkoutGroup.getId());
        }
        checkoutVoucherRepository.saveAll(applied);

        // Legacy single-voucher columns kept for compatibility: prefer platform, else store.
        Voucher legacyVoucher = platformVoucher != null ? platformVoucher : storeVoucher;
        BigDecimal legacyDiscount = platformVoucher != null ? platformDiscount : storeDiscount;
        checkoutGroup.setVoucherId(legacyVoucher.getId());
        checkoutGroup.setVoucherCode(legacyVoucher.getCode());
        checkoutGroup.setPlatformDiscount(platformVoucher != null ? platformDiscount : BigDecimal.ZERO);
        checkoutGroup.setDiscountAmount(legacyDiscount);
        return applied;
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private CheckoutResponse.AppliedVoucher toApplied(CheckoutVoucher v) {
        return v == null ? null : new CheckoutResponse.AppliedVoucher(
                v.getVoucherCode(), v.getVoucherId(), v.getIssuer().name(), v.getDiscountAmount());
    }

    private CheckoutResponse.AppliedVoucher findApplied(List<CheckoutVoucher> applied, VoucherIssuer issuer) {
        return applied.stream()
                .filter(v -> v.getIssuer() == issuer)
                .findFirst()
                .map(this::toApplied)
                .orElse(null);
    }

    private void distributeDiscount(List<Order> targetOrders, BigDecimal totalDiscount, boolean isPlatform) {
        if (totalDiscount.signum() <= 0 || targetOrders.isEmpty()) {
            return;
        }
        if (targetOrders.size() == 1) {
            Order order = targetOrders.get(0);
            BigDecimal applied = totalDiscount.min(order.getTotalAmount());
            if (isPlatform) {
                order.setPlatformDiscount(applied);
            } else {
                order.setShopDiscount(applied);
            }
            order.setTotalAmount(order.getTotalAmount().subtract(applied));
            return;
        }
        BigDecimal eligibleTotal = targetOrders.stream()
                .map(Order::getTotalAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (eligibleTotal.signum() <= 0) {
            return;
        }
        BigDecimal remaining = totalDiscount;
        for (int i = 0; i < targetOrders.size(); i++) {
            Order order = targetOrders.get(i);
            BigDecimal share = (i == targetOrders.size() - 1)
                    ? remaining.min(order.getTotalAmount())
                    : totalDiscount.multiply(order.getTotalAmount())
                        .divide(eligibleTotal, 0, RoundingMode.DOWN)
                        .min(remaining)
                        .min(order.getTotalAmount());
            remaining = remaining.subtract(share);
            if (isPlatform) {
                order.setPlatformDiscount(share);
            } else {
                order.setShopDiscount(share);
            }
            order.setTotalAmount(order.getTotalAmount().subtract(share));
        }
    }


    private Order createOrder(CheckoutGroup checkoutGroup, UUID buyerId, OrderGroupKey key,
                              List<Product> products, Map<UUID, Integer> quantities, CheckoutGroupRequest request,
                              Map<UUID, Offer> acceptedOffersByProductId){
        BigDecimal totalAmount = BigDecimal.ZERO;

        Order order = Order.builder()
                .checkoutGroup(checkoutGroup)
                .buyerId(buyerId)
                .sellerId(key.sellerId())
                .storeId(key.storeId())
                .orderCode(generateOrderCode())
                .status(request.method() == PaymentMethod.COD ? OrderStatus.PENDING_CONFIRMED : OrderStatus.PENDING_PAYMENT)
                .receiverName(request.receiverName())
                .receiverPhone(request.phoneNumber())
                .shippingAddress(request.shippingAddress())
                .note(request.note())
                .shippingFee(BigDecimal.ZERO)
                .totalAmount(totalAmount)
                .build();

        //calculate total amount of this order
        for(var p : products){
            int quantity = quantities.get(p.getId());

           Offer acceptedOffer = acceptedOffersByProductId.get(p.getId());
           BigDecimal unitPrice = acceptedOffer != null ? acceptedOffer.getPrice() : p.getPrice();

           BigDecimal subtotal = unitPrice.multiply(
                   BigDecimal.valueOf(quantity)
           );

            OrderItem item = OrderItem.builder()
                    .productId(p.getId())
                    .productName(p.getTitle())
                    .unitPrice(unitPrice)
                    .quantity(quantity)
                    .imageUrl(p.getImages() != null
                            && !p.getImages().isEmpty()
                            ? p.getImages().get(0)
                            : null)
                    .build();
            order.addOrderItem(item);
            totalAmount = totalAmount.add(subtotal);
        }

        //todo: substract shopdiscount
//        totalAmount = totalAmount.subtract(BigDecimal.valueOf(shopDiscount));

        order.setTotalAmount(totalAmount);

        return order;
    }
    private String generateOrderCode(){
        return "ORD-" + generate(5);
    }


}
