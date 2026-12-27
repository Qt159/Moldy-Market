package com.moldy.moldymarket.store.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.response.PagedResponse;
import com.moldy.moldymarket.role.entity.Role;
import com.moldy.moldymarket.role.repository.RoleRepository;
import com.moldy.moldymarket.security.RoleConstants;
import com.moldy.moldymarket.security.user.CustomUserDetails;
import com.moldy.moldymarket.store.dto.request.CreateStoreRequest;
import com.moldy.moldymarket.store.dto.request.UpdateStoreRequest;
import com.moldy.moldymarket.store.dto.request.UpdateStoreStatusRequest;
import com.moldy.moldymarket.store.dto.response.AdminStoreDetailResponse;
import com.moldy.moldymarket.store.dto.response.PublicStoreResponse;
import com.moldy.moldymarket.store.dto.response.StoreResponse;
import com.moldy.moldymarket.store.entity.Store;
import com.moldy.moldymarket.store.entity.StoreStatus;
import com.moldy.moldymarket.store.mapper.StoreMapper;
import com.moldy.moldymarket.store.repository.StoreRepository;
import com.moldy.moldymarket.store.repository.StoreStaffRepository;
import com.moldy.moldymarket.store.repository.StoreSpecifications;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.user.entity.UserStatus;
import com.moldy.moldymarket.user.repository.UserRepository;
import com.moldy.moldymarket.userrole.entity.UserRole;
import com.moldy.moldymarket.userrole.repository.UserRoleRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class StoreService {

    private static final Set<String> ALLOWED_SORT_FIELDS = Set.of("createdAt", "name", "status");
    private static final Sort DEFAULT_SORT = Sort.by(Sort.Direction.DESC, "createdAt");

    private final StoreRepository storeRepository;
    private final StoreStaffRepository storeStaffRepository;
    private final StoreMapper storeMapper;
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final UserRoleRepository userRoleRepository;

    // Mở gian hàng
    @Transactional
    public StoreResponse registerStore(Authentication authentication, CreateStoreRequest request) {
        UUID userId = extractUserId(authentication);

        // Serialize registration and staff invitations for the same account.
        User user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        if (storeStaffRepository.findByUserId(userId).isPresent()) {
            throw new AppException(ErrorCode.STAFF_ALREADY_EMPLOYED);
        }
        if (storeRepository.existsByOwnerId(userId)) {
            throw new AppException(ErrorCode.STORE_ALREADY_EXISTS);
        }

        Store store = new Store(userId, request.name(),
                request.description(), request.pickupAddress());

        Store savedStore = storeRepository.save(store);

        // Cấp role OWNER và gắn kèm storeId cho user
        Role ownerRole = roleRepository.findByName(RoleConstants.OWNER)
                .orElseThrow(() -> new IllegalStateException("OWNER role not found after seeding"));

        userRoleRepository.save(new UserRole(user, ownerRole, savedStore.getId()));

        return storeMapper.toResponse(savedStore);
    }

    // Cập nhật shop
    @Transactional
    public StoreResponse updateMyStore(Authentication authentication, UpdateStoreRequest request) {
        UUID userId = extractUserId(authentication);

        Store store = storeRepository.findByOwnerId(userId)
                .orElseThrow(() -> new AppException(ErrorCode.STORE_NOT_FOUND));

        if (store.getStatus() == StoreStatus.BLOCKED) {
            throw new AppException(ErrorCode.STORE_BLOCKED);
        }

        if (!store.getName().equalsIgnoreCase(request.name())
            && storeRepository.existsByNameIgnoreCase(request.name())) {
            throw new AppException(ErrorCode.STORE_NAME_TAKEN);
        }

        store.update(request.name(), request.description(), request.pickupAddress());

        return storeMapper.toResponse(store);
    }

    // Xem shop của mình
    public StoreResponse getMyStore(Authentication authentication) {
        UUID userId = extractUserId(authentication);

        Store store = storeRepository.findByOwnerId(userId)
                .orElseThrow(() -> new AppException(ErrorCode.STORE_NOT_FOUND));

        return storeMapper.toResponse(store);
    }

    // Xem shop
    public StoreResponse getStoreById(UUID storeId) {
        Store store = storeRepository.findById(storeId)
                .orElseThrow(() -> new AppException(ErrorCode.STORE_NOT_FOUND));

        return storeMapper.toResponse(store);
    }

    // Công khai: không lộ địa chỉ lấy hàng, ID chủ shop; shop bị khóa coi như không tồn tại
    public PublicStoreResponse getPublicStore(UUID storeId) {
        Store store = storeRepository.findById(storeId)
                .filter(s -> s.getStatus() != StoreStatus.BLOCKED)
                .orElseThrow(() -> new AppException(ErrorCode.STORE_BLOCKED));

        return storeMapper.toPublicResponse(store);
    }

    // Admin: Xem danh sách tất cả shop
    public PagedResponse<StoreResponse> getAllStores(Pageable pageable) {
        return getAllStores(null, null, pageable);
    }

    public PagedResponse<StoreResponse> getAllStores(String keyword, StoreStatus status, Pageable pageable) {
        Pageable safePageable = sanitizePageable(pageable);
        Specification<Store> spec = StoreSpecifications.keyword(keyword)
                .and(StoreSpecifications.hasStatus(status));

        Page<Store> page = storeRepository.findAll(spec, safePageable);

        List<StoreResponse> content = page.getContent().stream()
                .map(storeMapper::toResponse)
                .toList();

        return PagedResponse.of(page, content, safePageable);
    }

    // Admin khóa, mở shop
    @Transactional
    public StoreResponse updateStoreStatus(UUID storeId, UpdateStoreStatusRequest request) {
        Store store = storeRepository.findById(storeId)
                .orElseThrow(() -> new AppException(ErrorCode.STORE_NOT_FOUND));

        if(request.status().equals(StoreStatus.ACTIVE)){
            boolean ownerLocked = userRepository.findById(store.getOwnerId())
                    .map(owner -> owner.getStatus() == UserStatus.LOCKED)
                    .orElse(false);
            if(ownerLocked) throw new AppException(ErrorCode.STORE_OWNER_LOCKED);
            store.unblock();
        }
        else{
            //blocked admin manually -> blockedByOwnerLock = false
            store.block(null, null, Instant.now(), false);
        }

        return storeMapper.toResponse(store);
    }

    @Transactional
    public void blockStoreByOwnerLock(UUID ownerId, UUID actorId, String cleanReason){
        Store store = storeRepository.findByOwnerId(ownerId)
                .orElseThrow(() -> new AppException(ErrorCode.STORE_NOT_FOUND));

        if(store.getStatus().equals(StoreStatus.ACTIVE)){
            store.block(actorId, cleanReason, Instant.now(), true);
            storeRepository.save(store);
        }
    }

    @Transactional(readOnly = true)
    public AdminStoreDetailResponse getStoreDetail(UUID storeId) {
        Store store = storeRepository.findById(storeId)
                .orElseThrow(() -> new AppException(ErrorCode.STORE_NOT_FOUND));

        return storeMapper.toAdminDetailStoreResponse(store);
    }


    // Helper --------------------------------------
    private Pageable sanitizePageable(Pageable pageable) {
        List<Sort.Order> validOrders = pageable.getSort().stream()
                .filter(order -> ALLOWED_SORT_FIELDS.contains(order.getProperty()))
                .toList();
        Sort safeSort = validOrders.isEmpty() ? DEFAULT_SORT : Sort.by(validOrders);
        return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), safeSort);
    }

    private UUID extractUserId(Authentication authentication) {
        return ((CustomUserDetails) authentication.getPrincipal()).getUserId();
    }
}
