package com.moldy.moldymarket.store.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.product.entity.Product;
import com.moldy.moldymarket.store.entity.Store;
import com.moldy.moldymarket.store.repository.StoreRepository;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.user.entity.UserStatus;
import com.moldy.moldymarket.user.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SellerAvailabilityGuardTest {

    @Mock StoreRepository storeRepository;
    @Mock UserRepository userRepository;
    @InjectMocks SellerAvailabilityGuard guard;

    private Product storeProduct(UUID storeId) {
        Product p = mock(Product.class);
        lenient().when(p.getStoreId()).thenReturn(storeId);
        lenient().when(p.getSellerId()).thenReturn(UUID.randomUUID());
        return p;
    }

    private static void assertUnavailable(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.SELLER_UNAVAILABLE);
    }

    @Test
    @DisplayName("sản phẩm của shop ACTIVE → cho phép")
    void activeStore_ok() {
        UUID storeId = UUID.randomUUID();
        when(storeRepository.findById(storeId)).thenReturn(Optional.of(new Store(UUID.randomUUID(), "S", null, null)));
        assertThatCode(() -> guard.assertAvailable(storeProduct(storeId))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("sản phẩm của shop BLOCKED → SELLER_UNAVAILABLE")
    void blockedStore_rejected() {
        UUID storeId = UUID.randomUUID();
        Store store = new Store(UUID.randomUUID(), "S", null, null);
        store.block(UUID.randomUUID(), "x", java.time.Instant.now(), true);
        when(storeRepository.findById(storeId)).thenReturn(Optional.of(store));
        assertUnavailable(() -> guard.assertAvailable(storeProduct(storeId)));
    }

    @Test
    @DisplayName("người bán cá nhân bị khóa → SELLER_UNAVAILABLE; đang hoạt động → cho phép")
    void personalSeller_lockedRejected_activeOk() {
        Product p = storeProduct(null);
        User seller = new User();
        seller.setStatus(UserStatus.LOCKED);
        when(userRepository.findById(p.getSellerId())).thenReturn(Optional.of(seller));
        assertUnavailable(() -> guard.assertAvailable(p));

        seller.setStatus(UserStatus.ACTIVE);
        assertThatCode(() -> guard.assertAvailable(p)).doesNotThrowAnyException();
    }
}