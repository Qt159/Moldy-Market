package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.response.PagedResponse;
import com.moldy.moldymarket.order.dto.response.OrderResponse;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.mapper.OrderResponseAssembler;
import com.moldy.moldymarket.order.repository.OrderRepository;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class AdminOrderService {
    static int MAX_PAGE_SIZE = 100;
    static Instant FAR_FUTURE = Instant.parse("9999-01-01T00:00:00Z");

    OrderRepository orderRepository;
    OrderResponseAssembler orderResponses;

    @Transactional(readOnly = true)
    public PagedResponse<OrderResponse> searchOrders(int page, int size, OrderStatus status,
                                                     String keyword, LocalDate fromDate, LocalDate toDate) {
        if (page < 1 || size < 1 || size > MAX_PAGE_SIZE
                || (long) (page - 1) * size > Integer.MAX_VALUE
                || (fromDate != null && toDate != null && fromDate.isAfter(toDate))) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }

        var pageable = PageRequest.of(page - 1, size, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        String trimmed = keyword == null ? "" : keyword.trim();
        boolean hasKeyword = !trimmed.isEmpty();
        String keywordPattern =  hasKeyword ? "%" + trimmed.toLowerCase(Locale.ROOT) + "%" : "%";
        Instant fromInstant = fromDate == null ? Instant.EPOCH
                : fromDate.atStartOfDay().toInstant(ZoneOffset.UTC);
        Instant toInstant = toDate == null ? FAR_FUTURE
                : toDate.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        var idPage = orderRepository.findAdminOrderIdsFiltered(
                status != null, status != null ? status : OrderStatus.PENDING_PAYMENT,
                hasKeyword, keywordPattern,
                fromDate != null, fromInstant,
                toDate != null, toInstant,
                pageable);
        List<UUID> ids = idPage.getContent();
        if (ids.isEmpty()) {
            return PagedResponse.of(idPage, List.<OrderResponse>of(), pageable);
        }

        Map<UUID, Order> byId = orderRepository.findAllByIdInWithItemsAndCheckoutGroup(ids).stream()
                .collect(Collectors.toMap(Order::getId, Function.identity()));
        List<Order> ordered = ids.stream().map(byId::get).filter(o -> o != null).toList();
        return PagedResponse.of(idPage, orderResponses.toResponses(ordered), pageable);
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrder(UUID orderId) {
        List<Order> found = orderRepository.findAllByIdInWithItemsAndCheckoutGroup(List.of(orderId));
        if (found.isEmpty()) throw new AppException(ErrorCode.ORDER_NOT_EXISTED);
        return orderResponses.toResponse(found.get(0));
    }
}
