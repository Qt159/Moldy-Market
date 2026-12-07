package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.cart.service.CartService;
import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.response.PagedResponse;
import com.moldy.moldymarket.config.CurrentUser;
import com.moldy.moldymarket.order.dto.response.AdminOrderSummaryResponse;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.entity.OrderItem;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.mapper.OrderResponseAssembler;
import com.moldy.moldymarket.order.repository.CheckoutGroupRepository;
import com.moldy.moldymarket.order.repository.OrderRepository;
import com.moldy.moldymarket.payment.repository.PaymentRepository;
import com.moldy.moldymarket.product.repository.ProductRepository;
import com.moldy.moldymarket.store.repository.StoreRepository;
import com.moldy.moldymarket.voucher.service.VoucherService;
import com.moldy.moldymarket.wallet.service.WalletService;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderServiceAdminFilterTest {

    @Mock private OrderRepository orderRepository;
    @Mock private CurrentUser currentUser;
    @Mock private OrderResponseAssembler orderResponses;
    @Mock private CheckoutGroupRepository checkoutGroupRepository;
    @Mock private PaymentRepository paymentRepository;
    @Mock private ProductRepository productRepository;
    @Mock private StoreRepository storeRepository;
    @Mock private CartService cartService;
    @Mock private ApplicationEventPublisher applicationEventPublisher;
    @Mock private VoucherService voucherService;
    @Mock private WalletService walletService;

    @InjectMocks
    private OrderService orderService;

    @Test
    @DisplayName("should route unfiltered 2-arg call to findAllProjectedBy with fixed sort")
    void should_routeUnfilteredCall_when_noFiltersProvided() {
        Pageable requested = PageRequest.of(0, 20, Sort.by("orderCode"));
        AdminOrderSummaryResponse summary = new AdminOrderSummaryResponse(
                UUID.randomUUID(), "ORD0000001", OrderStatus.CONFIRMED, BigDecimal.valueOf(100_000), Instant.now());

        when(orderRepository.findAllProjectedBy(any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(summary), PageRequest.of(0, 20), 1));

        PagedResponse<AdminOrderSummaryResponse> result = orderService.getAdminOrders(null, requested);

        ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
        verify(orderRepository).findAllProjectedBy(pageableCaptor.capture());
        verify(orderRepository, never()).findAll(any(Specification.class), any(Pageable.class));

        assertThat(pageableCaptor.getValue().getSort())
                .isEqualTo(Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        assertThat(result.content()).containsExactly(summary);
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.totalElements()).isEqualTo(1L);
    }

    @Test
    @DisplayName("should route status-only call to findAllProjectedByStatus")
    void should_routeStatusOnlyCall_when_onlyStatusProvided() {
        Pageable requested = PageRequest.of(1, 10);
        when(orderRepository.findAllProjectedByStatus(eq(OrderStatus.SHIPPING), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(1, 10), 0));

        PagedResponse<AdminOrderSummaryResponse> result = orderService.getAdminOrders(
                OrderStatus.SHIPPING, "   ", null, null, requested);

        verify(orderRepository).findAllProjectedByStatus(eq(OrderStatus.SHIPPING), any(Pageable.class));
        verify(orderRepository, never()).findAll(any(Specification.class), any(Pageable.class));
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.content()).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("should escape keyword and convert VN timezone dates via Specification")
    void should_escapeKeywordAndConvertVnDates_when_filtersProvided() {
        Pageable requested = PageRequest.of(0, 20, Sort.by(Sort.Direction.ASC, "totalAmount"));
        LocalDate from = LocalDate.of(2026, 12, 1);
        LocalDate to = LocalDate.of(2026, 12, 2);
        UUID orderId = UUID.randomUUID();
        Instant createdAt = Instant.parse("2026-12-01T08:00:00Z");

        Order entity = Order.builder()
                .orderCode("ORD_100%\\A")
                .status(OrderStatus.COMPLETED)
                .totalAmount(BigDecimal.valueOf(250_000))
                .shippingFee(BigDecimal.ZERO)
                .receiverName("Buyer")
                .receiverPhone("0900000000")
                .shippingAddress("Hanoi")
                .build();
        ReflectionTestUtils.setField(entity, "id", orderId);
        ReflectionTestUtils.setField(entity, "createdAt", createdAt);

        when(orderRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(entity), PageRequest.of(0, 20), 1));

        PagedResponse<AdminOrderSummaryResponse> result = orderService.getAdminOrders(
                OrderStatus.COMPLETED, "  ORD_100%\\a  ", from, to, requested);

        ArgumentCaptor<Specification<Order>> specCaptor = ArgumentCaptor.forClass(Specification.class);
        ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
        verify(orderRepository).findAll(specCaptor.capture(), pageableCaptor.capture());

        assertThat(pageableCaptor.getValue().getSort())
                .isEqualTo(Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        assertThat(result.content()).containsExactly(new AdminOrderSummaryResponse(
                orderId, "ORD_100%\\A", OrderStatus.COMPLETED, BigDecimal.valueOf(250_000), createdAt));
        assertThat(result.totalElements()).isEqualTo(1L);

        // Execute captured Specification against mock CriteriaBuilder to verify exact predicates & VN bounds
        Root<Order> root = mock(Root.class);
        CriteriaQuery<?> query = mock(CriteriaQuery.class);
        CriteriaBuilder cb = mock(CriteriaBuilder.class);
        Path<Object> statusPath = mock(Path.class);
        Path<String> codePath = mock(Path.class);
        Path<Object> createdPath = mock(Path.class);
        Expression<String> loweredCode = mock(Expression.class);
        Predicate p1 = mock(Predicate.class);
        Predicate p2 = mock(Predicate.class);
        Predicate p3 = mock(Predicate.class);
        Predicate p4 = mock(Predicate.class);

        when(root.get("status")).thenReturn(statusPath);
        stubProductNameSubquery(query);
        when(root.<String>get("orderCode")).thenReturn(codePath);
        Path<String> receiverNamePath = mock(Path.class);
        Path<String> receiverPhonePath = mock(Path.class);
        when(root.<String>get("receiverName")).thenReturn(receiverNamePath);
        when(root.<String>get("receiverPhone")).thenReturn(receiverPhonePath);
        when(root.get("createdAt")).thenReturn(createdPath);
        when(cb.lower(nullable(Expression.class)))
                .thenAnswer(call -> call.getArgument(0) == codePath ? loweredCode : null);
        when(cb.equal(statusPath, OrderStatus.COMPLETED)).thenReturn(p1);
        when(cb.or(any(Predicate[].class))).thenReturn(p2);
        when(cb.like(nullable(Expression.class), eq("%ord\\_100\\%\\\\a%"), eq('\\'))).thenReturn(p2);
        when(cb.greaterThanOrEqualTo(any(), eq(Instant.parse("2026-11-30T17:00:00Z")))).thenReturn(p3);
        when(cb.lessThan(any(), eq(Instant.parse("2026-12-02T17:00:00Z")))).thenReturn(p4);
        when(cb.and(any(Predicate.class), any(Predicate.class))).thenReturn(p1);

        specCaptor.getValue().toPredicate(root, query, cb);

        verify(cb).equal(statusPath, OrderStatus.COMPLETED);
        verify(cb).like(loweredCode, "%ord\\_100\\%\\\\a%", '\\');
        verify(cb).greaterThanOrEqualTo(any(), eq(Instant.parse("2026-11-30T17:00:00Z")));
        verify(cb).lessThan(any(), eq(Instant.parse("2026-12-02T17:00:00Z")));
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("should omit null predicates for keyword-only filter so Postgres never binds untyped nulls")
    void should_omitNullPredicates_when_onlyKeywordProvided() {
        Pageable requested = PageRequest.of(0, 20);
        when(orderRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

        orderService.getAdminOrders(null, "ORD", null, null, requested);

        ArgumentCaptor<Specification<Order>> specCaptor = ArgumentCaptor.forClass(Specification.class);
        verify(orderRepository).findAll(specCaptor.capture(), any(Pageable.class));

        Root<Order> root = mock(Root.class);
        CriteriaQuery<?> query = mock(CriteriaQuery.class);
        CriteriaBuilder cb = mock(CriteriaBuilder.class);
        Path<String> codePath = mock(Path.class);
        Expression<String> loweredCode = mock(Expression.class);
        Predicate likePred = mock(Predicate.class);

        stubProductNameSubquery(query);
        when(root.<String>get("orderCode")).thenReturn(codePath);
        Path<String> receiverNamePath = mock(Path.class);
        Path<String> receiverPhonePath = mock(Path.class);
        when(root.<String>get("receiverName")).thenReturn(receiverNamePath);
        when(root.<String>get("receiverPhone")).thenReturn(receiverPhonePath);
        when(cb.lower(nullable(Expression.class)))
                .thenAnswer(call -> call.getArgument(0) == codePath ? loweredCode : null);
        when(cb.or(any(Predicate[].class))).thenReturn(likePred);

        Predicate result = specCaptor.getValue().toPredicate(root, query, cb);
        assertThat(result).isSameAs(likePred);
        verify(root, never()).get("status");
        verify(cb, never()).greaterThanOrEqualTo(any(), any(Instant.class));
        verify(cb, never()).lessThan(any(), any(Instant.class));
    }

    @SuppressWarnings("unchecked")
    private void stubProductNameSubquery(CriteriaQuery<?> query) {
        Subquery<Integer> matchingItems = mock(Subquery.class);
        Root<OrderItem> item = mock(Root.class);
        when(query.subquery(Integer.class)).thenReturn(matchingItems);
        when(matchingItems.from(OrderItem.class)).thenReturn(item);
        when(matchingItems.select(any())).thenReturn(matchingItems);
    }

    @Test
    @DisplayName("should throw INVALID_REQUEST when from date is after to date")
    void should_throwInvalidRequest_when_fromAfterTo() {
        Pageable requested = PageRequest.of(0, 20);
        LocalDate from = LocalDate.of(2026, 12, 5);
        LocalDate to = LocalDate.of(2026, 12, 1);

        assertThatThrownBy(() -> orderService.getAdminOrders(null, "ORD", from, to, requested))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_REQUEST)
                .hasMessage("from must not be after to");

        verify(orderRepository, never()).findAll(any(Specification.class), any(Pageable.class));
        verify(orderRepository, never()).findAllProjectedBy(any());
        verify(orderRepository, never()).findAllProjectedByStatus(any(), any());
    }
}
