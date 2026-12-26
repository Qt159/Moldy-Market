package com.moldy.moldymarket.voucher.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.store.entity.Store;
import com.moldy.moldymarket.store.entity.StoreStatus;
import com.moldy.moldymarket.store.repository.StoreRepository;
import com.moldy.moldymarket.voucher.dto.CreateVoucherRequest;
import com.moldy.moldymarket.voucher.dto.UpdateVoucherRequest;
import com.moldy.moldymarket.voucher.dto.VoucherCheckResponse;
import com.moldy.moldymarket.voucher.dto.VoucherResponse;
import com.moldy.moldymarket.voucher.model.DiscountType;
import com.moldy.moldymarket.voucher.model.Voucher;
import com.moldy.moldymarket.voucher.model.VoucherIssuer;
import com.moldy.moldymarket.voucher.repository.VoucherRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class VoucherService {

    private final VoucherRepository voucherRepository;
    private final StoreRepository storeRepository;
    private final JdbcClient jdbcClient;

    @Transactional
    public VoucherResponse createVoucher(CreateVoucherRequest request) {
        return create(request, VoucherIssuer.PLATFORM, null);
    }

    @Transactional
    public VoucherResponse createStoreVoucher(CreateVoucherRequest request, UUID ownerId) {
        Store store = getActiveOwnerStore(ownerId);
        return create(request, VoucherIssuer.STORE, store);
    }

    private VoucherResponse create(CreateVoucherRequest request, VoucherIssuer issuer, Store store) {
        validateConfiguration(request.getDiscountType(), request.getDiscountValue(),
                request.getExpiredAt(), request.getMinimumOrderValue(), request.getMaximumDiscount());
        String code = normalizeCode(request.getCode());
        if (voucherRepository.existsByCode(code)) {
            throw new AppException(ErrorCode.VOUCHER_CODE_ALREADY_EXISTS);
        }
        Voucher voucher = new Voucher();
        voucher.setCode(code);
        voucher.setIssuer(issuer);
        voucher.setStore(store);
        voucher.setDiscountType(request.getDiscountType());
        voucher.setDiscountValue(request.getDiscountValue());
        voucher.setRemainingQuantity(request.getRemainingQuantity());
        voucher.setExpiredAt(request.getExpiredAt());
        voucher.setMinimumOrderValue(request.getMinimumOrderValue());
        voucher.setMaximumDiscount(request.getMaximumDiscount());
        try {
            Voucher saved = voucherRepository.saveAndFlush(voucher);
            log.info("Voucher created. code={}, issuer={}", code, issuer);
            return new VoucherResponse(saved);
        } catch (DataIntegrityViolationException exception) {
            throw new AppException(ErrorCode.VOUCHER_CODE_ALREADY_EXISTS);
        }
    }

    public VoucherCheckResponse checkVoucher(String rawCode) {
        Voucher voucher = findByCode(rawCode);
        boolean valid = voucher.isActive()
                && voucher.getExpiredAt().isAfter(Instant.now())
                && voucher.getRemainingQuantity() > 0;
        return new VoucherCheckResponse(voucher, valid);
    }

    public List<VoucherCheckResponse> getAvailableVouchers(List<UUID> storeIds) {
        Instant now = Instant.now();
        List<Voucher> vouchers = (storeIds == null || storeIds.isEmpty())
                ? voucherRepository.findAvailablePlatformVouchers(now)
                : voucherRepository.findAvailableForStores(storeIds, now);
        return vouchers.stream()
                .map(voucher -> new VoucherCheckResponse(voucher, true))
                .toList();
    }

    public List<VoucherResponse> getAllVouchers() {
        return voucherRepository.findAll().stream().map(VoucherResponse::new).toList();
    }

    public VoucherResponse getVoucherByCode(String code) {
        return new VoucherResponse(findByCode(code));
    }

    public List<VoucherResponse> getMyStoreVouchers(UUID ownerId) {
        Store store = getActiveOwnerStore(ownerId);
        return voucherRepository.findAllByStore_IdOrderByCreatedAtDesc(store.getId())
                .stream().map(VoucherResponse::new).toList();
    }

    public VoucherResponse getMyStoreVoucher(String code, UUID ownerId) {
        return new VoucherResponse(findOwnedStoreVoucher(code, ownerId));
    }

    @Transactional
    public VoucherResponse updateMyStoreVoucher(String code, UUID ownerId, UpdateVoucherRequest request) {
        Store store = getActiveOwnerStore(ownerId);
        Voucher voucher = voucherRepository.findByCodeForUpdate(normalizeCode(code))
                .filter(v -> v.getIssuer() == VoucherIssuer.STORE
                        && v.getStore() != null && v.getStore().getId().equals(store.getId()))
                .orElseThrow(() -> new AppException(ErrorCode.VOUCHER_NOT_FOUND));
        validateConfiguration(request.discountType(), request.discountValue(), request.expiredAt(),
                request.minimumOrderValue(), request.maximumDiscount());
        voucher.setDiscountType(request.discountType());
        voucher.setDiscountValue(request.discountValue());
        voucher.setRemainingQuantity(request.remainingQuantity());
        voucher.setExpiredAt(request.expiredAt());
        voucher.setMinimumOrderValue(request.minimumOrderValue());
        voucher.setMaximumDiscount(request.maximumDiscount());
        return new VoucherResponse(voucherRepository.save(voucher));
    }

    @Transactional
    public void deactivateMyStoreVoucher(String code, UUID ownerId) {
        Voucher voucher = findOwnedStoreVoucherForUpdate(code, ownerId);
        voucher.setActive(false);
        voucherRepository.save(voucher);
    }

    public Voucher requirePlatformVoucher(String code) {
        Voucher voucher = validateAndGet(code);
        if (voucher.getIssuer() != VoucherIssuer.PLATFORM || voucher.getStore() != null) {
            throw new AppException(ErrorCode.VOUCHER_NOT_APPLICABLE);
        }
        return voucher;
    }

    public Voucher requireStoreVoucher(String code, UUID expectedStoreId) {
        Voucher voucher = validateAndGet(code);
        if (voucher.getIssuer() != VoucherIssuer.STORE || voucher.getStore() == null) {
            throw new AppException(ErrorCode.VOUCHER_NOT_APPLICABLE);
        }
        if (expectedStoreId == null || !voucher.getStore().getId().equals(expectedStoreId)) {
            throw new AppException(ErrorCode.VOUCHER_STORE_MISMATCH);
        }
        return voucher;
    }

    public Voucher requireStoreVoucher(String code) {
        Voucher voucher = validateAndGet(code);
        if (voucher.getIssuer() != VoucherIssuer.STORE || voucher.getStore() == null) {
            throw new AppException(ErrorCode.VOUCHER_NOT_APPLICABLE);
        }
        return voucher;
    }

    public Voucher validateAndGet(String code) {
        Voucher voucher = findByCode(code);
        if (!voucher.isActive()) throw new AppException(ErrorCode.VOUCHER_NOT_APPLICABLE);
        if (!voucher.getExpiredAt().isAfter(Instant.now())) {
            throw new AppException(ErrorCode.VOUCHER_EXPIRED);
        }
        if (voucher.getRemainingQuantity() <= 0) {
            throw new AppException(ErrorCode.VOUCHER_OUT_OF_STOCK);
        }
        return voucher;
    }

    @Transactional
    public void consumeVoucher(Voucher voucher, boolean reserveForOnlinePayment) {
        int updated = reserveForOnlinePayment
                ? voucherRepository.reserveOne(voucher.getId())
                : voucherRepository.consumeOne(voucher.getId());
        if (updated != 1) throw new AppException(ErrorCode.VOUCHER_OUT_OF_STOCK);
    }

    @Transactional // giữ trước lượt sử dụng voucher khi checkout
    public void reserveRedemption(UUID voucherId, UUID userId, UUID checkoutId) {
        int inserted = jdbcClient.sql("""
                INSERT INTO voucher_redemptions (voucher_id, user_id, checkout_id)
                VALUES (:voucherId, :userId, :checkoutId)
                ON CONFLICT (voucher_id, user_id) DO NOTHING
                """).param("voucherId", voucherId).param("userId", userId)
                .param("checkoutId", checkoutId).update();
        if (inserted != 1) throw new AppException(ErrorCode.VOUCHER_ALREADY_USED);
    }

    @Transactional // hủy giữ trước
    public void releaseRedemption(UUID checkoutId) {
        jdbcClient.sql("DELETE FROM voucher_redemptions WHERE checkout_id = :checkoutId")
                .param("checkoutId", checkoutId).update();
    }

    // Removing the redemption and restoring its quantity are one atomic operation.
    // A later cancellation in the same checkout cannot restore this voucher again.
    @Transactional
    public void restoreCancelledRedemptions(UUID checkoutId, UUID storeId, boolean wholeCheckout) {
        if (!wholeCheckout && storeId == null) return;
        var ids = jdbcClient.sql("""
                DELETE FROM voucher_redemptions r USING vouchers v
                WHERE r.checkout_id = :checkoutId AND r.voucher_id = v.id
                  AND (:whole OR (v.issuer = 'STORE' AND v.store_id = :storeId))
                RETURNING r.voucher_id
                """).param("checkoutId", checkoutId).param("whole", wholeCheckout)
                .param("storeId", storeId).query(UUID.class).list();
        for (UUID id : ids.stream().sorted().toList()) {
            if (voucherRepository.restoreOne(id) != 1) {
                throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
            }
        }
    }

    @Transactional // xác nhận sử dụng
    public void finalizeReservation(UUID voucherId) {
        if (voucherRepository.finalizeReservation(voucherId) != 1) {
            throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        }
    }

    @Transactional
    public void releaseReservation(UUID voucherId) {
        if (voucherRepository.releaseReservation(voucherId) != 1) {
            throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        }
    }

    @Transactional
    public void reserveRedemptions(Collection<UUID> voucherIds, UUID userId, UUID checkoutId) {
        for (UUID voucherId : voucherIds) reserveRedemption(voucherId, userId, checkoutId);
    }

    @Transactional
    public void finalizeReservations(Collection<UUID> voucherIds) {
        for (UUID voucherId : voucherIds) finalizeReservation(voucherId);
    }

    @Transactional
    public void releaseReservations(Collection<UUID> voucherIds) {
        for (UUID voucherId : voucherIds) releaseReservation(voucherId);
    }

    public BigDecimal calculateDiscount(Voucher voucher, BigDecimal eligibleAmount) {
        if (eligibleAmount.signum() < 0) throw new IllegalArgumentException("Eligible amount cannot be negative");
        if (voucher.getMinimumOrderValue() != null
                && eligibleAmount.compareTo(voucher.getMinimumOrderValue()) < 0) {
            throw new AppException(ErrorCode.VOUCHER_MINIMUM_ORDER_NOT_MET);
        }
        BigDecimal discount = voucher.getDiscountType() == DiscountType.PERCENT
                ? eligibleAmount.multiply(voucher.getDiscountValue())
                    .divide(BigDecimal.valueOf(100), 2, RoundingMode.DOWN)
                : voucher.getDiscountValue();
        if (voucher.getMaximumDiscount() != null) {
            discount = discount.min(voucher.getMaximumDiscount());
        }
        return discount.min(eligibleAmount).max(BigDecimal.ZERO);
    }

    private Voucher findOwnedStoreVoucher(String code, UUID ownerId) {
        Store store = getActiveOwnerStore(ownerId);
        return voucherRepository.findByCode(normalizeCode(code))
                .filter(v -> v.getIssuer() == VoucherIssuer.STORE && v.getStore() != null
                        && v.getStore().getId().equals(store.getId()))
                .orElseThrow(() -> new AppException(ErrorCode.VOUCHER_NOT_FOUND));
    }

    private Voucher findOwnedStoreVoucherForUpdate(String code, UUID ownerId) {
        Store store = getActiveOwnerStore(ownerId);
        return voucherRepository.findByCodeForUpdate(normalizeCode(code))
                .filter(v -> v.getIssuer() == VoucherIssuer.STORE && v.getStore() != null
                        && v.getStore().getId().equals(store.getId()))
                .orElseThrow(() -> new AppException(ErrorCode.VOUCHER_NOT_FOUND));
    }

    private Store getActiveOwnerStore(UUID ownerId) {
        Store store = storeRepository.findByOwnerId(ownerId)
                .orElseThrow(() -> new AppException(ErrorCode.STORE_NOT_FOUND));
        if (store.getStatus() == StoreStatus.BLOCKED) throw new AppException(ErrorCode.STORE_BLOCKED);
        return store;
    }

    private Voucher findByCode(String code) {
        return voucherRepository.findByCode(normalizeCode(code))
                .orElseThrow(() -> new AppException(ErrorCode.VOUCHER_NOT_FOUND));
    }

    public static String normalizeCode(String code) {
        if (code == null || code.isBlank()) throw new AppException(ErrorCode.INVALID_REQUEST);
        return code.trim().toUpperCase(Locale.ROOT);
    }

    private void validateConfiguration(DiscountType type, BigDecimal value, Instant expiredAt,
            BigDecimal minimumOrderValue, BigDecimal maximumDiscount) {
        if (type == null || value == null || value.signum() <= 0 || expiredAt == null
                || !expiredAt.isAfter(Instant.now())) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Voucher values and expiry must be valid and future dated");
        }
        if (type == DiscountType.PERCENT && value.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Percentage discount cannot exceed 100");
        }
        if (minimumOrderValue != null && minimumOrderValue.signum() < 0) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Minimum order value cannot be negative");
        }
        if (maximumDiscount != null && (maximumDiscount.signum() <= 0 || type != DiscountType.PERCENT)) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Maximum discount is only valid for percentage vouchers");
        }
    }
}
