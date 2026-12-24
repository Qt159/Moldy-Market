package com.moldy.moldymarket.product.service;

import com.moldy.moldymarket.adminaudit.AdminAuditEntry.Action;
import com.moldy.moldymarket.adminaudit.AdminAuditService;
import com.moldy.moldymarket.appraisal.request.service.AppraisalRequestService;
import com.moldy.moldymarket.catalog.CatalogService;

import com.moldy.moldymarket.category.service.CategoryService;
import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.ratelimit.RateLimitPolicy;
import com.moldy.moldymarket.common.ratelimit.InMemoryRateLimiter;
import com.moldy.moldymarket.common.ratelimit.RateLimiter;
import com.moldy.moldymarket.common.response.PagedResponse;
import com.moldy.moldymarket.common.storage.enums.FilePurpose;
import com.moldy.moldymarket.common.storage.service.FileStorageService;
import com.moldy.moldymarket.common.storage.repository.StoredFileRepository;
import com.moldy.moldymarket.common.util.LikePatternUtils;
import com.moldy.moldymarket.product.dto.*;
import com.moldy.moldymarket.product.entity.PricingStrategy;
import com.moldy.moldymarket.product.entity.Product;
import com.moldy.moldymarket.product.entity.ProductStatus;
import com.moldy.moldymarket.product.mapper.ProductMapper;
import com.moldy.moldymarket.product.repository.ProductRepository;
import com.moldy.moldymarket.product.repository.ProductSpecifications;
import com.moldy.moldymarket.security.PermissionConstants;
import com.moldy.moldymarket.security.user.CustomUserDetails;
import com.moldy.moldymarket.store.entity.Store;
import com.moldy.moldymarket.store.service.StoreAccessGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ProductService {

    private final ProductRepository productRepository;
    private final CategoryService categoryService;
    private final ProductMapper productMapper;
    private final StoreAccessGuard storeAccessGuard;
    private final RateLimiter rateLimiter;
    private final FileStorageService fileStorageService;
    private final StoredFileRepository storedFileRepository;
    private final AdminAuditService audit;
    private static final Set<String> SORTABLE_FIELDS = Set.of("createdAt", "price", "title");

    private static final Set<ProductStatus> MODERATION_STATUSES = Set.of(
            ProductStatus.ACTIVE, ProductStatus.HIDDEN,
            ProductStatus.SOLD, ProductStatus.REMOVED
    );

    private static final Set<ProductStatus> SELLER_SETTABLE = Set.of(
            ProductStatus.ACTIVE, ProductStatus.HIDDEN
    );

    private static final Set<ProductStatus> COUNTED_STATUSES = Set.of(
            ProductStatus.ACTIVE, ProductStatus.HIDDEN, ProductStatus.PENDING_APPRAISAL);
    private final AppraisalRequestService appraisalRequestService;
    private final CatalogService catalogService;
    private static final int MAX_LISTINGS_PERSONAL = 200;
    private static final int MAX_LISTINGS_PER_STORE = 1000;

    private void enforceCreateLimits(UUID sellerId, UUID storeId) {
        if (storeId != null) {
            long total = productRepository.countByStoreIdAndStatusIn(storeId, COUNTED_STATUSES);
            if (total >= MAX_LISTINGS_PER_STORE) {
                throw new AppException(ErrorCode.PRODUCT_LIMIT_REACHED,
                        "Store has reached the limit of " + MAX_LISTINGS_PER_STORE);
            }
        } else {
            long total = productRepository.countBySellerIdAndStoreIdIsNullAndStatusIn(sellerId, COUNTED_STATUSES);
            if (total >= MAX_LISTINGS_PERSONAL) {
                throw new AppException(ErrorCode.PRODUCT_LIMIT_REACHED,
                        "You have reached the limit of " + MAX_LISTINGS_PERSONAL + " listings");
            }
        }

    }

    @Transactional
    public ProductResponse create(Authentication authentication, CreateProductRequest request) {
        UUID userId = extractUserId(authentication);
        boolean requestAppraisal = Boolean.TRUE.equals(request.requestAppraisal());

        // Chặn spam
        rateLimiter.check(RateLimitPolicy.PRODUCT_CREATE, userId.toString());

        // MVP: chỉ nhánh seller tự set giá. Auto-Pricing (SPE-UC01)/Appraiser (AP-UC02) làm đợt sau.
        if (request.pricingStrategy() != PricingStrategy.SELLER_SET) {
            throw new AppException(ErrorCode.PRICING_STRATEGY_NOT_SUPPORTED);
        }

        categoryService.validateProductCategory(request.categoryId());

        Store store = null;
        if (request.storeId() != null) {
            store = storeAccessGuard.requireStoreAccess(request.storeId(), userId, PermissionConstants.PRODUCT_CREATE);
        }
        if (request.catalogVariantKey() != null) {
            catalogService.validateVariant(request.categoryId(), request.catalogVariantKey());
        }
        if (requestAppraisal) {
            if (request.storeId() == null) {
                throw new AppException(ErrorCode.INVALID_REQUEST, "Appraisal before publishing requires a store");
            }
            storeAccessGuard.requireStoreAccess(request.storeId(), userId, PermissionConstants.APPRAISAL_REQUEST_CREATE);
            boolean noPhotos = (request.imageFileIds() == null || request.imageFileIds().isEmpty())
                    && (request.images() == null || request.images().isEmpty());
            if (noPhotos || request.description() == null || request.description().isBlank()) {
                throw new AppException(ErrorCode.APPRAISAL_LISTING_DETAILS_REQUIRED);
            }
        }

        if (request.imageFileIds() != null && request.images() != null && !request.images().isEmpty()) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Use either images or imageFileIds");
        }
        if (request.imageFileIds() != null) {
            fileStorageService.validateAndLinkFiles(request.imageFileIds(), userId, FilePurpose.PRODUCT_IMAGE);
            if (requestAppraisal && storedFileRepository.findAllById(request.imageFileIds()).stream()
                    .noneMatch(file -> file.getContentType().startsWith("image/"))) {
                throw new AppException(ErrorCode.APPRAISAL_LISTING_DETAILS_REQUIRED);
            }
        }

        enforceCreateLimits(userId, request.storeId());

        UUID productSellerId = store != null && store.getOwnerId() != null ? store.getOwnerId() : userId;
        Product product = new Product(productSellerId, request.storeId(), request.categoryId(),
                request.title(), request.description(), request.price(), request.condition(),
                request.pricingStrategy(), request.imageFileIds() == null ? request.images() : null, request.attributes());
        product.changeCatalogVariant(request.catalogVariantKey());
        if (request.imageFileIds() != null) product.setImageFileIds(request.imageFileIds());
        if (request.allowOffer() != null) product.setAllowOffer(request.allowOffer());

        if (requestAppraisal) product.changeStatus(ProductStatus.PENDING_APPRAISAL);
        Product saved = productRepository.save(product);
        if (requestAppraisal) appraisalRequestService.createForPendingListing(saved);
        return withMedia(productMapper.toResponse(saved));
    }

    @Transactional
    public ProductResponse update(Authentication authentication, UUID id, UpdateProductRequest request) {
        Product product = findActiveOrThrow(id);
        requireOwnership(authentication, product);
        requiredEditable(product);

        if (!product.getVersion().equals(request.version())) {
            throw new AppException(ErrorCode.CONCURRENT_MODIFICATION);
        }

        String variantKey = request.catalogVariantKey();
        if (variantKey != null && !variantKey.isEmpty()) {
            catalogService.validateVariant(product.getCategoryId(), variantKey);
        }

        if (request.imageFileIds() != null && request.images() != null) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Use either images or imageFileIds");
        }
        if (request.imageFileIds() != null) {
            fileStorageService.unlinkFiles(product.getImageFileIds());
            fileStorageService.validateAndLinkFiles(request.imageFileIds(), extractUserId(authentication), FilePurpose.PRODUCT_IMAGE);
            product.setImageFileIds(request.imageFileIds());
            product.clearLegacyImages();
        } else if (request.images() != null) {
            fileStorageService.unlinkFiles(product.getImageFileIds());
            product.setImageFileIds(List.of());
        }

        product.update(request.title(), request.description(), request.price(),
                request.condition(), request.images(), request.attributes());
        if (variantKey != null) product.changeCatalogVariant(variantKey.isEmpty() ? null : variantKey);
        if (request.allowOffer() != null) product.setAllowOffer(request.allowOffer());

        return withMedia(productMapper.toResponse(product));
    }

    @Transactional
    public void changeStatus(Authentication authentication, UUID id, ProductStatus newStatus) {
        if (!SELLER_SETTABLE.contains(newStatus)) {
            throw new AppException(ErrorCode.PRODUCT_STATUS_NOT_ALLOWED);
        }

        Product product = findActiveOrThrow(id);
        requireOwnership(authentication, product);
        requireNotRemoved(product);

        // Trạng thái hiện tại không nằm trong danh sách (ví dụ SOLD): không cho đổi
        if (!SELLER_SETTABLE.contains(product.getStatus())) {
            throw new AppException(ErrorCode.PRODUCT_STATUS_LOCKED);
        }

        requireNotReserved(product);
        product.changeStatus(newStatus);
    }

    @Transactional
    public void softDelete(Authentication authentication, UUID id) {
        Product product = findActiveOrThrow(id);
        requireOwnership(authentication, product);
        requiredEditable(product);
        product.changeStatus(ProductStatus.DELETED);
    }

    @Transactional(readOnly = true)
    public PagedResponse<ProductResponse> getMyProducts(
            Authentication authentication,
            Pageable pageable
    ) {
        UUID sellerId = extractUserId(authentication);
        validateSort(pageable);

        Page<Product> page = productRepository.findBySellerIdAndStoreIdIsNullAndStatusIn(
                sellerId,
                SELLER_SETTABLE,
                pageable
        );

        return PagedResponse.of(page, page.map(p -> withMedia(productMapper.toResponse(p))).getContent(), pageable);
    }

    public PagedResponse<ProductResponse> getStoreProducts(
            Authentication authentication,
            UUID storeId,
            Pageable pageable
    ) {
        UUID userId = extractUserId(authentication);
        storeAccessGuard.requireStoreAccess(storeId, userId, PermissionConstants.PRODUCT_MANAGE_OWN);
        validateSort(pageable);

        Page<Product> page = productRepository.findByStoreIdAndStatusIn(
                storeId,
                COUNTED_STATUSES,
                pageable
        );

        return PagedResponse.of(page, page.map(p -> withMedia(productMapper.toResponse(p))).getContent(), pageable);
    }

    public PagedResponse<ProductResponse> search(ProductFilterRequest filter, Pageable pageable) {
        validateSort(pageable);
        Specification<Product> spec = Specification.where(ProductSpecifications.statusActive())
                .and(ProductSpecifications.sellerAndStoreVisible())
                .and(ProductSpecifications.keyword(filter.keyword()))
                .and(ProductSpecifications.categoryId(filter.categoryId()))
                .and(ProductSpecifications.priceBetween(filter.minPrice(), filter.maxPrice()))
                .and(ProductSpecifications.condition(filter.condition()));

        Page<Product> page = productRepository.findAll(spec, pageable);
        List<ProductResponse> content = page.map(p -> withMedia(productMapper.toPublicResponse(p))).getContent();

        return PagedResponse.of(page, content, pageable);
    }

    // getById: chủ sở hữu và người kiểm duyệt xem đầy đủ, người khác xem bản công khai
    public ProductResponse getById(Authentication authentication, UUID id) {
        Product product = findActiveOrThrow(id);

        //  Sản phẩm không ACTIVE: chỉ người sở hữu mới xem được
        boolean privileged = isOwnerSide(authentication, product)
                || hasAuthority(authentication, PermissionConstants.PRODUCT_MODERATE);

        if (!privileged && !isPubliclyVisible(id))
            throw new AppException(ErrorCode.PRODUCT_NOT_FOUND);

        return withMedia(privileged ? productMapper.toResponse(product) : productMapper.toPublicResponse(product));
    }

    @Transactional
    public ProductResponse removeProduct(Authentication authentication, UUID id, RemoveProductRequest request) {
        Product product = productRepository.findByIdForUpdate(id)
                .filter(item -> item.getStatus() != ProductStatus.DELETED)
                .orElseThrow(() -> new AppException(ErrorCode.PRODUCT_NOT_FOUND));

        if (product.getStatus() == ProductStatus.REMOVED) {
            throw new AppException(ErrorCode.PRODUCT_ALREADY_REMOVED);
        }
        if (product.getStatus() != ProductStatus.ACTIVE) {
            throw new AppException(ErrorCode.PRODUCT_STATUS_LOCKED);
        }

        requireNotReserved(product);
        UUID actorId = extractUserId(authentication);
        product.remove(actorId, request.reason());
        audit.record(actorId, Action.PRODUCT_REMOVE, id, ProductStatus.ACTIVE, product.getStatus());
        return withMedia(productMapper.toResponse(product));
    }

    @Transactional
    public ProductResponse restoreProduct(UUID id) {
        Product product = productRepository.findByIdForUpdate(id)
                .filter(item -> item.getStatus() != ProductStatus.DELETED)
                .orElseThrow(() -> new AppException(ErrorCode.PRODUCT_NOT_FOUND));
        if (product.getStatus() != ProductStatus.REMOVED) {
            throw new AppException(ErrorCode.PRODUCT_NOT_REMOVED);
        }
        product.restore();
        audit.record(Action.PRODUCT_RESTORE, id, ProductStatus.REMOVED, product.getStatus());
        return withMedia(productMapper.toResponse(product));
    }

    public PagedResponse<ProductResponse> getModerationProducts(
            ProductStatus status, Pageable pageable
    ) {
        return getModerationProducts(status, null, pageable);
    }

    public PagedResponse<ProductResponse> getModerationProducts(
            ProductStatus status, String keyword, Pageable pageable
    ) {
        return getModerationProducts(status, keyword, null, pageable);
    }

    public PagedResponse<ProductResponse> getModerationProducts(
            ProductStatus status, String keyword, UUID storeId, Pageable pageable
    ) {
        validateSort(pageable);

        if (status != null && !MODERATION_STATUSES.contains(status)) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }

        Set<ProductStatus> statuses = status == null ? MODERATION_STATUSES : Set.of(status);
        Page<Product> page = storeId == null && LikePatternUtils.toContainsPattern(keyword) == null
                ? productRepository.findByStatusIn(statuses, pageable)
                : productRepository.findAll(
                        ProductSpecifications.statusIn(statuses)
                                .and(ProductSpecifications.keyword(keyword))
                                .and(ProductSpecifications.storeId(storeId)),
                        pageable);

        var content = page.map(productMapper::toResponse).getContent();
        return PagedResponse.of(page, content, pageable);
    }

    // -- Helpers ---------------------------------

    private boolean isOwnerSide(Authentication authentication, Product product) {
        // Chưa đăng nhập: authentication là null hoặc không phải CustomUserDetails
        if (authentication == null || !(authentication.getPrincipal() instanceof CustomUserDetails details)) {
            return false;
        }

        UUID userId = details.getUserId();

        if (product.belongsToStore()) {
            return storeAccessGuard.isStoreMember(product.getStoreId(), userId);
        }

        return product.getSellerId().equals(userId);
    }

    private Product findActiveOrThrow(UUID id) {
        return productRepository.findByIdAndStatusNot(id, ProductStatus.DELETED)
                .orElseThrow(() -> new AppException(ErrorCode.PRODUCT_NOT_FOUND));
    }

    private void requireOwnership(Authentication authentication, Product product) {
        UUID userId = extractUserId(authentication);
        if (product.belongsToStore()) {
            storeAccessGuard.requireStoreAccess(product.getStoreId(), userId, PermissionConstants.PRODUCT_MANAGE_OWN);
        } else if (!product.getSellerId().equals(userId)) {
            throw new AppException(ErrorCode.PRODUCT_ACCESS_DENIED);
        }
    }

    private UUID extractUserId(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof CustomUserDetails details)) {
            throw new AppException(ErrorCode.UNAUTHORIZED);
        }
        return details.getUserId();
    }

    private boolean isPubliclyVisible(UUID id) {
        return productRepository.exists(
                Specification.where(ProductSpecifications.hasId(id))
                        .and(ProductSpecifications.statusActive())
                        .and(ProductSpecifications.sellerAndStoreVisible()));
    }

    private ProductResponse withMedia(ProductResponse response) {
        return new ProductResponse(response.id(), response.sellerId(), response.storeId(), response.categoryId(),
                response.title(), response.description(), response.price(), response.condition(), response.status(),
                response.pricingStrategy(), response.images(), response.attributes(), response.createdAt(),
                response.removalReason(), response.version(), response.imageFileIds() == null ? List.of() : response.imageFileIds(),
                nullToEmpty(fileStorageService.getMediaViews(response.imageFileIds())), response.allowOffer(),
                response.verifiedAppraiserId(), response.catalogVariantKey());
    }

    private <T> List<T> nullToEmpty(List<T> values) { return values == null ? List.of() : values; }

    private void requireNotRemoved(Product product) {
        if (product.getStatus() == ProductStatus.REMOVED) {
            throw new AppException(ErrorCode.PRODUCT_REMOVED);
        }
    }

    private boolean hasAuthority(Authentication authentication, String authority) {
        return authentication != null && authentication.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals(authority));
    }

    // Seller chỉ được sửa bài đang ACTIVE hoặc HIDDEN
    private void requiredEditable(Product product) {
        requireNotRemoved(product);
        requireNotReserved(product);
        if (!SELLER_SETTABLE.contains(product.getStatus())) {
            throw new AppException(ErrorCode.PRODUCT_STATUS_LOCKED);
        }
    }

    private void requireNotReserved(Product product) {
        if (product.isReservedAt(java.time.Instant.now())) {
            throw new AppException(ErrorCode.PRODUCT_RESERVED);
        }
    }

    private void validateSort(Pageable pageable) {
        for (Sort.Order order : pageable.getSort()) {
            if (!SORTABLE_FIELDS.contains(order.getProperty())) {
                throw new AppException(ErrorCode.INVALID_REQUEST,
                        "Unsupported sort field. Allowed: createdAt, price, title");
            }
        }
    }

}
