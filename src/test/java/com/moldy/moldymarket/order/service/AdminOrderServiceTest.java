package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.order.dto.response.OrderResponse;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.mapper.OrderResponseAssembler;
import com.moldy.moldymarket.order.repository.OrderRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminOrderServiceTest {
    @Mock OrderRepository repository;
    @Mock OrderResponseAssembler assembler;
    @InjectMocks AdminOrderService service;

    @Test
    @DisplayName("tìm đơn: trang 1-based, mới nhất trước, giữ đúng thứ tự id và metadata phân trang")
    void search_mapsInIdOrder_andKeepsPagingMetadata() {
        UUID id1 = UUID.randomUUID(), id2 = UUID.randomUUID();
        Order o1 = mock(Order.class), o2 = mock(Order.class);
        when(o1.getId()).thenReturn(id1);
        when(o2.getId()).thenReturn(id2);
        OrderResponse r1 = mock(OrderResponse.class), r2 = mock(OrderResponse.class);
        var pageable = PageRequest.of(1, 2, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        when(repository.findAdminOrderIdsFiltered(eq(true), eq(OrderStatus.SHIPPING), eq(false), any(), eq(false), any(), eq(false), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(id1, id2), pageable, 5));
        // repository trả ngược thứ tự: service phải sắp lại theo id đã phân trang
        when(repository.findAllByIdInWithItemsAndCheckoutGroup(List.of(id1, id2))).thenReturn(List.of(o2, o1));
        when(assembler.toResponses(List.of(o1, o2))).thenReturn(List.of(r1, r2));

        var result = service.searchOrders(2, 2, OrderStatus.SHIPPING, null, null, null);

        assertThat(result.content()).containsExactly(r1, r2);
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.size()).isEqualTo(2);
        assertThat(result.totalElements()).isEqualTo(5);
        assertThat(result.hasNext()).isTrue();
        ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
        verify(repository).findAdminOrderIdsFiltered(eq(true), eq(OrderStatus.SHIPPING), eq(false), any(), eq(false), any(), eq(false), any(), captor.capture());
        assertThat(captor.getValue()).isEqualTo(pageable);
    }

    @Test
    @DisplayName("tìm đơn: từ khóa được cắt khoảng trắng, hạ chữ thường; 'đến ngày' tính hết ngày đó")
    void search_normalizesKeywordAndDateRange() {
        Page<UUID> empty = Page.empty(PageRequest.of(0, 20));
        when(repository.findAdminOrderIdsFiltered(anyBoolean(), any(), anyBoolean(), any(), anyBoolean(), any(), anyBoolean(), any(), any(Pageable.class))).thenReturn(empty);

        var result = service.searchOrders(1, 20, null, "  ORD-ABC ", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 3));

        assertThat(result.content()).isEmpty();
        verify(repository).findAdminOrderIdsFiltered(
                eq(false), any(OrderStatus.class),
                eq(true), eq("%ord-abc%"),
                eq(true), eq(Instant.parse("2026-12-01T00:00:00Z")),
                eq(true), eq(Instant.parse("2026-12-04T00:00:00Z")),
                any(Pageable.class));
        verify(repository, never()).findAllByIdInWithItemsAndCheckoutGroup(any());
    }

    @Test
    @DisplayName("tìm đơn không lọc: không truyền null nào xuống query (tránh lỗi kiểu tham số của PostgreSQL)")
    void search_withoutFilters_passesNoNullParameters() {
        when(repository.findAdminOrderIdsFiltered(anyBoolean(), any(), anyBoolean(), any(), anyBoolean(), any(), anyBoolean(), any(), any(Pageable.class)))
                .thenReturn(Page.empty(PageRequest.of(0, 20)));

        service.searchOrders(1, 20, null, "   ", null, null);

        verify(repository).findAdminOrderIdsFiltered(
                eq(false), eq(OrderStatus.PENDING_PAYMENT),
                eq(false), eq("%"),
                eq(false), eq(Instant.EPOCH),
                eq(false), any(Instant.class),
                any(Pageable.class));
    }

    @Test
    @DisplayName("tìm đơn: tham số sai bị từ chối trước khi chạm DB")
    void search_rejectsInvalidParams() {
        assertThatThrownBy(() -> service.searchOrders(0, 20, null, null, null, null))
                .isInstanceOf(AppException.class);
        assertThatThrownBy(() -> service.searchOrders(1, 101, null, null, null, null))
                .isInstanceOf(AppException.class);
        assertThatThrownBy(() -> service.searchOrders(1, 20, null, null,
                LocalDate.of(2026, 12, 5), LocalDate.of(2026, 12, 1)))
                .isInstanceOf(AppException.class);
        verify(repository, never()).findAdminOrderIdsFiltered(anyBoolean(), any(), anyBoolean(), any(), anyBoolean(), any(), anyBoolean(), any(), any());
    }

    @Test
    @DisplayName("chi tiết: admin xem được đơn của người khác; không có thì ORDER_NOT_EXISTED")
    void detail_foundAndNotFound() {
        UUID id = UUID.randomUUID();
        Order order = mock(Order.class);
        OrderResponse response = mock(OrderResponse.class);
        when(repository.findAllByIdInWithItemsAndCheckoutGroup(List.of(id))).thenReturn(List.of(order));
        when(assembler.toResponse(order)).thenReturn(response);
        assertThat(service.getOrder(id)).isSameAs(response);

        UUID missing = UUID.randomUUID();
        when(repository.findAllByIdInWithItemsAndCheckoutGroup(List.of(missing))).thenReturn(List.of());
        assertThatThrownBy(() -> service.getOrder(missing))
                .isInstanceOfSatisfying(AppException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.ORDER_NOT_EXISTED));
    }

}