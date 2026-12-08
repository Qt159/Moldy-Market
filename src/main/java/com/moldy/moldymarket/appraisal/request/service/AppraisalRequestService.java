package com.moldy.moldymarket.appraisal.request.service;

import com.moldy.moldymarket.appraisal.assignment.entity.AppraisalAssignment;
import com.moldy.moldymarket.appraisal.assignment.repository.AppraisalAssignmentRepository;
import com.moldy.moldymarket.appraisal.report.entity.AppraisalReport;
import com.moldy.moldymarket.appraisal.report.repository.AppraisalReportRepository;
import com.moldy.moldymarket.appraisal.request.dto.request.CreateAppraisalRequestDto;
import com.moldy.moldymarket.appraisal.request.dto.response.AppraisalRequestResponse;
import com.moldy.moldymarket.appraisal.request.entity.AppraisalRequest;
import com.moldy.moldymarket.appraisal.request.entity.AppraisalRequestStatus;
import com.moldy.moldymarket.appraisal.request.mapper.AppraisalRequestMapper;
import com.moldy.moldymarket.appraisal.request.repository.AppraisalRequestRepository;
import com.moldy.moldymarket.catalog.CatalogService;
import com.moldy.moldymarket.category.entity.Category;
import com.moldy.moldymarket.category.repository.CategoryRepository;
import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.storage.dto.response.MediaViewResponse;
import com.moldy.moldymarket.common.storage.service.FileStorageService;
import com.moldy.moldymarket.pricing.entity.ReferencePriceEntity;
import com.moldy.moldymarket.pricing.reference.repository.ReferencePriceRepository;
import com.moldy.moldymarket.product.entity.Product;
import com.moldy.moldymarket.product.entity.ProductStatus;
import com.moldy.moldymarket.product.repository.ProductRepository;
import com.moldy.moldymarket.security.PermissionConstants;
import com.moldy.moldymarket.store.entity.Store;
import com.moldy.moldymarket.store.entity.StoreStatus;
import com.moldy.moldymarket.store.repository.StoreRepository;
import com.moldy.moldymarket.store.service.StoreAccessGuard;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.user.repository.UserRepository;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AppraisalRequestService {

    private final AppraisalRequestRepository requestRepository;
    private final AppraisalRequestMapper requestMapper;
    private final ProductRepository productRepository;
    private final AppraisalAssignmentRepository assignmentRepository;
    private final AppraisalReportRepository reportRepository;
    private final CategoryRepository categoryRepository;
    private final ReferencePriceRepository referencePriceRepository;
    private final CatalogService catalogService;
    private final UserRepository userRepository;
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

        return enrichSingle(requestRepository.save(request), false);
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
        return enrichSingle(request, true);
    }

    public Page<AppraisalRequestResponse> getMyRequests(UUID sellerId, Pageable pageable) {
        UUID storeId = storeAccessGuard.findAccessibleStoreId(sellerId, PermissionConstants.APPRAISAL_REQUEST_CREATE)
                .orElse(null);
        return enrichPage(requestRepository.findSellerRequests(sellerId, storeId, pageable));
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
        return enrichPage(requestRepository
                .findEligibleOpenRequests(userId, Instant.now(), pageable));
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

    private AppraisalRequestResponse enrichSingle(AppraisalRequest request, boolean fullMedia) {
        List<AppraisalRequestResponse> enriched = enrichList(List.of(request), fullMedia);
        return enriched.isEmpty() ? requestMapper.toResponse(request) : enriched.get(0);
    }

    private Page<AppraisalRequestResponse> enrichPage(Page<AppraisalRequest> page) {
        List<AppraisalRequest> content = page.getContent();
        if (content.isEmpty()) {
            return page.map(requestMapper::toResponse);
        }
        List<AppraisalRequestResponse> enriched = enrichList(content, false);
        Map<UUID, AppraisalRequestResponse> byId = enriched.stream()
                .collect(Collectors.toMap(AppraisalRequestResponse::id, Function.identity(), (a, b) -> a));
        return page.map(item -> byId.getOrDefault(item.getId(), requestMapper.toResponse(item)));
    }

    private List<AppraisalRequestResponse> enrichList(List<AppraisalRequest> requests, boolean fullMedia) {
        if (requests.isEmpty()) {
            return List.of();
        }
        Set<UUID> listingIds = requests.stream()
                .map(AppraisalRequest::getListingId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<UUID, Product> productsById = listingIds.isEmpty()
                ? Map.of()
                : productRepository.findAllById(listingIds).stream()
                        .filter(product -> product.getStatus() != ProductStatus.DELETED)
                        .collect(Collectors.toMap(Product::getId, Function.identity()));

        Set<UUID> categoryIds = productsById.values().stream()
                .map(Product::getCategoryId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<UUID, Category> categoriesById = categoryIds.isEmpty()
                ? Map.of()
                : categoryRepository.findAllById(categoryIds).stream()
                        .collect(Collectors.toMap(Category::getId, Function.identity()));

        List<UUID> requestIds = requests.stream().map(AppraisalRequest::getId).toList();
        Map<UUID, AppraisalAssignment> assignmentsByRequestId = requestIds.isEmpty()
                ? Map.of()
                : assignmentRepository.findAllByAppraisalRequestIdIn(requestIds).stream()
                        .collect(Collectors.toMap(
                                AppraisalAssignment::getAppraisalRequestId,
                                Function.identity(),
                                (a, b) -> b));

        List<UUID> assignmentIds = assignmentsByRequestId.values().stream()
                .map(AppraisalAssignment::getId)
                .toList();
        Map<UUID, AppraisalReport> latestReportsByAssignmentId = new HashMap<>();
        if (!assignmentIds.isEmpty()) {
            for (AppraisalReport report : reportRepository.findAllByAssignmentIdInOrderByRevisionNumberDesc(assignmentIds)) {
                latestReportsByAssignmentId.putIfAbsent(report.getAssignmentId(), report);
            }
        }

        Set<UUID> appraiserUserIds = assignmentsByRequestId.values().stream()
                .map(AppraisalAssignment::getAppraiserId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<UUID, User> usersById = appraiserUserIds.isEmpty()
                ? Map.of()
                : userRepository.findAllById(appraiserUserIds).stream()
                        .collect(Collectors.toMap(User::getId, Function.identity()));

        Map<UUID, List<MediaViewResponse>> mediaByProductId = new HashMap<>();
        if (fullMedia) {
            productsById.values().forEach(product ->
                    mediaByProductId.put(product.getId(), fileStorageService.getMediaViews(product.getImageFileIds())));
        } else {
            List<UUID> firstFileIds = productsById.values().stream()
                    .map(Product::getImageFileIds)
                    .filter(ids -> ids != null && !ids.isEmpty())
                    .map(ids -> ids.get(0))
                    .distinct()
                    .toList();
            Map<UUID, MediaViewResponse> viewsByFileId = firstFileIds.isEmpty()
                    ? Map.of()
                    : fileStorageService.getMediaViews(firstFileIds).stream()
                            .collect(Collectors.toMap(MediaViewResponse::id, Function.identity(), (a, b) -> a));
            productsById.values().forEach(product -> {
                List<UUID> ids = product.getImageFileIds();
                if (ids != null && !ids.isEmpty()) {
                    MediaViewResponse firstView = viewsByFileId.get(ids.get(0));
                    if (firstView != null) {
                        mediaByProductId.put(product.getId(), List.of(firstView));
                    }
                }
            });
        }

        Map<UUID, List<ReferencePriceEntity>> refPricesByCategory = new HashMap<>();
        for (UUID categoryId : categoryIds) {
            refPricesByCategory.put(categoryId, referencePriceRepository.findByCategoryId(categoryId));
        }

        List<AppraisalRequestResponse> result = new ArrayList<>(requests.size());
        for (AppraisalRequest req : requests) {
            AppraisalRequestResponse base = requestMapper.toResponse(req);
            Product product = productsById.get(req.getListingId());
            AppraisalRequestResponse.ListingPreview listing = null;
            if (product != null) {
                Category category = categoriesById.get(product.getCategoryId());
                BigDecimal referencePrice = resolveReferencePrice(product, refPricesByCategory);
                listing = new AppraisalRequestResponse.ListingPreview(
                        product.getTitle(),
                        product.getDescription(),
                        product.getCondition(),
                        product.getImages(),
                        mediaByProductId.getOrDefault(product.getId(), List.of()),
                        product.getStatus() == ProductStatus.PENDING_APPRAISAL,
                        product.getCategoryId(),
                        category != null ? category.getName() : null,
                        referencePrice
                );
            }

            AppraisalAssignment assignment = assignmentsByRequestId.get(req.getId());
            UUID assignmentId = assignment != null ? assignment.getId() : null;
            String assignmentStatus = assignment != null ? assignment.getStatus().name() : null;
            AppraisalReport latestReport = assignment != null ? latestReportsByAssignmentId.get(assignment.getId()) : null;
            String latestReportStatus = latestReport != null ? latestReport.getStatus().name() : null;
            BigDecimal latestAssessedValue = latestReport != null ? latestReport.getAssessedValue() : null;
            User appraiserUser = assignment != null ? usersById.get(assignment.getAppraiserId()) : null;
            String appraiserName = appraiserUser != null ? appraiserUser.getFullName() : null;

            result.add(new AppraisalRequestResponse(
                    base.id(),
                    base.listingId(),
                    base.sellerId(),
                    base.description(),
                    base.expectedPrice(),
                    base.status(),
                    base.deadline(),
                    base.createdAt(),
                    base.updatedAt(),
                    listing,
                    assignmentId,
                    assignmentStatus,
                    latestReportStatus,
                    latestAssessedValue,
                    appraiserName
            ));
        }
        return result;
    }

    private BigDecimal resolveReferencePrice(
            Product product,
            Map<UUID, List<ReferencePriceEntity>> refPricesByCategory
    ) {
        if (product.getCatalogVariantKey() != null && !product.getCatalogVariantKey().isBlank()) {
            try {
                var refs = catalogService.priceReferences(product.getCatalogVariantKey());
                if (refs != null && !refs.isEmpty()) {
                    return BigDecimal.valueOf(refs.get(0).medianPriceVnd());
                }
            } catch (RuntimeException ignored) {
                // Catalog tables may be absent in isolated test schemas; fall back to reference_prices.
            }
        }
        List<ReferencePriceEntity> candidates = refPricesByCategory.getOrDefault(product.getCategoryId(), List.of());
        if (candidates.isEmpty() || product.getTitle() == null) {
            return null;
        }
        String titleLower = product.getTitle().toLowerCase(Locale.ROOT);
        Map<String, Object> attrs = product.getAttributes();
        String attrBrand = attrs != null && attrs.get("brand") != null
                ? String.valueOf(attrs.get("brand")).toLowerCase(Locale.ROOT)
                : "";
        String attrModel = attrs != null && attrs.get("model") != null
                ? String.valueOf(attrs.get("model")).toLowerCase(Locale.ROOT)
                : "";

        ReferencePriceEntity bestMatch = null;
        int bestLength = -1;
        for (ReferencePriceEntity candidate : candidates) {
            if (candidate.getBrand() == null || candidate.getModelName() == null) {
                continue;
            }
            String brand = candidate.getBrand().toLowerCase(Locale.ROOT).trim();
            String model = candidate.getModelName().toLowerCase(Locale.ROOT).trim();
            if (brand.isEmpty() || model.isEmpty()) {
                continue;
            }
            boolean attrMatched = !attrModel.isEmpty()
                    && (attrBrand.isEmpty() || attrBrand.contains(brand))
                    && attrModel.contains(model);
            boolean titleMatched = titleLower.contains(brand) && titleLower.contains(model);
            if ((attrMatched || titleMatched) && model.length() > bestLength) {
                bestMatch = candidate;
                bestLength = model.length();
            }
        }
        return bestMatch != null ? bestMatch.getReferencePrice() : null;
    }
}
