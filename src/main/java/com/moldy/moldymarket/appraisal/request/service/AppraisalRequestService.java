package com.moldy.moldymarket.appraisal.request.service;

import com.moldy.moldymarket.appraisal.request.entity.AppraisalRequestStatus;
import com.moldy.moldymarket.appraisal.request.dto.request.CreateAppraisalRequestDto;
import com.moldy.moldymarket.appraisal.request.dto.response.AppraisalRequestResponse;
import com.moldy.moldymarket.appraisal.request.entity.AppraisalRequest;
import com.moldy.moldymarket.appraisal.request.mapper.AppraisalRequestMapper;
import com.moldy.moldymarket.appraisal.request.repository.AppraisalRequestRepository;
import com.moldy.moldymarket.appraisal.assignment.repository.AppraisalAssignmentRepository;
import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.storage.service.FileStorageService;
import com.moldy.moldymarket.product.entity.Product;
import com.moldy.moldymarket.product.entity.ProductStatus;
import com.moldy.moldymarket.product.repository.ProductRepository;
import com.moldy.moldymarket.security.PermissionConstants;
import com.moldy.moldymarket.store.service.StoreAccessGuard;
import com.moldy.moldymarket.store.entity.Store;
import com.moldy.moldymarket.store.entity.StoreStatus;
import com.moldy.moldymarket.store.repository.StoreRepository;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

import java.time.Instant;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AppraisalRequestService {

    private final AppraisalRequestRepository requestRepository;
    private final AppraisalRequestMapper requestMapper;
    private final ProductRepository productRepository;
    private final AppraisalAssignmentRepository assignmentRepository;
    private final StoreAccessGuard storeAccessGuard;
    private final FileStorageService fileStorageService;
    private final StoreRepository storeRepository;

    @Transactional
    public AppraisalRequestResponse create(CreateAppraisalRequestDto dto, UUID sellerId) {
        Product product = productRepository.findById(dto.listingId())
                .orElseThrow(() -> new AppException(ErrorCode.PRODUCT_NOT_FOUND));
        if (product.belongsToStore()) {
            storeAccessGuard.requireStoreAccess(product.getStoreId(), sellerId,
                    PermissionConstants.APPRAISAL_REQUEST_CREATE);
            lockShopForNewAppraisal(product.getStoreId());
        } else if (!product.getSellerId().equals(sellerId)) {
            throw new AppException(ErrorCode.PRODUCT_ACCESS_DENIED);
        }
        if (product.getStatus() != ProductStatus.ACTIVE && product.getStatus() != ProductStatus.HIDDEN) {
            throw new AppException(ErrorCode.PRODUCT_STATUS_LOCKED);
        }
        AppraisalRequest request = requestMapper.toEntity(dto, sellerId);

        return requestMapper.toResponse(requestRepository.save(request));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void createForPendingListing(Product product) {
        lockShopForNewAppraisal(product.getStoreId());
        requestRepository.save(new AppraisalRequest(product.getId(), product.getSellerId(),
                product.getTitle(), product.getPrice(), null));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockShopForNewAppraisal(UUID storeId) {
        Store store = lockShop(storeId);
        if (store.isAppraisalCoolingDown(Instant.now())) {
            throw new AppException(ErrorCode.APPRAISAL_SHOP_COOLDOWN);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void requeueAfterRejection(AppraisalRequest request, Product product) {
        Store store = lockShop(product.getStoreId());
        store.recordAppraisalRejection(Instant.now());
        request.cancel();
        requestRepository.save(new AppraisalRequest(request.getListingId(), request.getSellerId(),
                request.getDescription(), request.getExpectedPrice(), null));
    }

    private Store lockShop(UUID storeId) {
        Store store = storeRepository.findByIdForUpdate(storeId)
                .orElseThrow(() -> new AppException(ErrorCode.STORE_NOT_FOUND));
        if (store.getStatus() == StoreStatus.BLOCKED) {
            throw new AppException(ErrorCode.STORE_BLOCKED);
        }
        return store;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void requireApplicationWorkflow(AppraisalRequest request) {
        Product product = productRepository.findById(request.getListingId())
                .orElseThrow(() -> new AppException(ErrorCode.PRODUCT_NOT_FOUND));
        if (product.getStatus() == ProductStatus.PENDING_APPRAISAL) {
            throw new AppException(ErrorCode.DATA_CONFLICT, "The appraiser must claim this request directly");
        }
        if (product.belongsToStore()) lockShopForNewAppraisal(product.getStoreId());
    }

    public AppraisalRequestResponse getById(UUID requestId, UUID userId) {
        AppraisalRequest request = findRequestById(requestId);
        boolean participant = isSellerSide(request, userId)
                || assignmentRepository.existsByAppraisalRequestIdAndAppraiserId(requestId, userId);
        boolean openForApplication = request.isOpen()
                && (request.getDeadline() == null || request.getDeadline().isAfter(Instant.now()));
        if (!participant && (!openForApplication || !requestRepository.canAppraise(requestId, userId))) {
            throw new AccessDeniedException("You cannot view this appraisal request");
        }
        AppraisalRequestResponse response = requestMapper.toResponse(request);
        Product product = productRepository.findByIdAndStatusNot(request.getListingId(), ProductStatus.DELETED)
                .orElse(null);
        if (product == null) return response;

        var listing = new AppraisalRequestResponse.ListingPreview(product.getTitle(), product.getDescription(),
                product.getCondition(), product.getImages(), fileStorageService.getMediaViews(product.getImageFileIds()),
                product.getStatus() == ProductStatus.PENDING_APPRAISAL);
        return new AppraisalRequestResponse(response.id(), response.listingId(), response.sellerId(),
                response.description(), response.expectedPrice(), response.status(), response.deadline(),
                response.createdAt(), response.updatedAt(), listing);
    }

    public Page<AppraisalRequestResponse> getMyRequests(UUID sellerId, Pageable pageable) {
        UUID storeId = storeAccessGuard.findAccessibleStoreId(sellerId, PermissionConstants.APPRAISAL_REQUEST_CREATE)
                .orElse(null);
        return requestRepository.findSellerRequests(sellerId, storeId, pageable)
                            .map(requestMapper::toResponse);
    }

    public boolean isSellerSide(AppraisalRequest request, UUID userId) {
        return productRepository.findById(request.getListingId())
                .filter(Product::belongsToStore)
                .map(product -> storeAccessGuard.hasStorePermission(product.getStoreId(), userId,
                        PermissionConstants.APPRAISAL_REQUEST_CREATE))
                .orElseGet(() -> request.isSeller(userId));
    }

    public boolean isSellerSide(UUID requestId, UUID userId) {
        return isSellerSide(findRequestById(requestId), userId);
    }

    public Page<AppraisalRequestResponse> getOpenRequests(UUID userId, Pageable pageable) {
        return requestRepository
                .findEligibleOpenRequests(userId, Instant.now(), pageable)
                .map(requestMapper::toResponse);
    }

    @Transactional
    public void cancel(UUID requestId, UUID sellerId) {
        AppraisalRequest request = requestRepository.findByIdForUpdate(requestId)
                .orElseThrow(() -> new EntityNotFoundException("Appraisal request not found: " + requestId));

        if (!isSellerSide(request, sellerId)) {
            throw new AccessDeniedException(
                    "You are not allowed to cancel this request");
        }

        if (request.getStatus() != AppraisalRequestStatus.OPEN) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Only open requests can be cancelled here");
        }
        request.cancel();
        releasePendingListing(request);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void releasePendingListing(AppraisalRequest request) {
        productRepository.findByIdForUpdate(request.getListingId())
                .filter(product -> product.getStatus() == ProductStatus.PENDING_APPRAISAL)
                .ifPresent(product -> product.changeStatus(ProductStatus.HIDDEN));
    }

    private AppraisalRequest findRequestById(UUID requestId) {
        return requestRepository.findById(requestId)
                .orElseThrow(() -> new EntityNotFoundException(
                        "Appraisal request not found: " + requestId));
    }
}
