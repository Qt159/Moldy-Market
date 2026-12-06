package com.moldy.moldymarket.store.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.product.entity.Product;
import com.moldy.moldymarket.store.entity.StoreStatus;
import com.moldy.moldymarket.store.repository.StoreRepository;
import com.moldy.moldymarket.user.entity.UserStatus;
import com.moldy.moldymarket.user.repository.UserRepository;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.stereotype.Component;

/**
 * Prevented sellers from new transactions(add to cart, create offer, checkout, or something which are relevant to this blocked store)
 */
@Component
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class SellerAvailabilityGuard {
    StoreRepository storeRepository;
    UserRepository userRepository;

    public void assertAvailable(Product product) {
        boolean unavailable;
        if (product.getStoreId() != null) {
            unavailable = storeRepository.findById(product.getStoreId())
                    .map(store -> store.getStatus() == StoreStatus.BLOCKED)
                    .orElse(true);
        } else {
            unavailable = userRepository.findById(product.getSellerId())
                    .map(seller -> seller.getStatus() != UserStatus.ACTIVE)
                    .orElse(true);
        }
        if (unavailable) throw new AppException(ErrorCode.SELLER_UNAVAILABLE);
    }

}
