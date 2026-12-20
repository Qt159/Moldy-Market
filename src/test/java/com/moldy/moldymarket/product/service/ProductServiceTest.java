package com.moldy.moldymarket.product.service;

import com.moldy.moldymarket.adminaudit.AdminAuditService;
import com.moldy.moldymarket.appraisal.request.service.AppraisalRequestService;

import com.moldy.moldymarket.category.service.CategoryService;
import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.storage.service.FileStorageService;
import com.moldy.moldymarket.common.storage.enums.FilePurpose;
import com.moldy.moldymarket.common.ratelimit.RateLimitPolicy;
import com.moldy.moldymarket.common.ratelimit.RateLimiter;
import com.moldy.moldymarket.common.storage.service.FileStorageService;
import com.moldy.moldymarket.product.dto.CreateProductRequest;
import com.moldy.moldymarket.product.dto.ProductResponse;
import com.moldy.moldymarket.product.dto.RemoveProductRequest;
import com.moldy.moldymarket.product.dto.UpdateProductRequest;
import com.moldy.moldymarket.product.entity.PricingStrategy;
import com.moldy.moldymarket.product.entity.Product;
import com.moldy.moldymarket.product.entity.ProductCondition;
import com.moldy.moldymarket.product.entity.ProductStatus;
import com.moldy.moldymarket.product.mapper.ProductMapper;
import com.moldy.moldymarket.product.repository.ProductRepository;
import com.moldy.moldymarket.security.PermissionConstants;
import com.moldy.moldymarket.security.user.CustomUserDetails;
import com.moldy.moldymarket.store.entity.Store;
import com.moldy.moldymarket.store.service.StoreAccessGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.data.jpa.domain.Specification;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProductServiceTest {
    @Mock private AdminAuditService audit;
    @Mock private AppraisalRequestService appraisalRequestService;

    @Mock
    private ProductRepository productRepository;

    @Mock
    private CategoryService categoryService;

    @Mock
    private ProductMapper productMapper;

    @Mock
    private StoreAccessGuard storeAccessGuard;

    @Mock
    private RateLimiter rateLimiter;

    @Mock
    private FileStorageService fileStorageService;

    @InjectMocks
    private ProductService productService;

    private UUID sellerId;
    private UUID categoryId;
    private UUID productId;
    private Product sampleProduct;

    @BeforeEach
    void setUp() {
        sellerId = UUID.randomUUID();
        categoryId = UUID.randomUUID();
        productId = UUID.randomUUID();

        sampleProduct = new Product(
                sellerId, null, categoryId,
                "ThinkPad T14", "Great laptop",
                BigDecimal.valueOf(15000000), ProductCondition.LIKE_NEW,
                PricingStrategy.SELLER_SET, List.of("https://example.com/img1.jpg"), Map.of("ram", "16GB")
        );
        ReflectionTestUtils.setField(sampleProduct, "id", productId);
        ReflectionTestUtils.setField(sampleProduct, "version", 1L);
    }

    private Authentication mockAuth(UUID uid) {
        Authentication auth = mock(Authentication.class);
        CustomUserDetails userDetails = mock(CustomUserDetails.class);
        when(userDetails.getUserId()).thenReturn(uid);
        when(auth.getPrincipal()).thenReturn(userDetails);
        return auth;
    }

    @Test
    @DisplayName("should create personal product successfully when valid")
    void should_createProduct_when_requestValid() {
        // Arrange
        Authentication auth = mockAuth(sellerId);
        CreateProductRequest request = new CreateProductRequest(
                null, categoryId, "ThinkPad T14", "Great laptop",
                BigDecimal.valueOf(15000000), ProductCondition.LIKE_NEW,
                PricingStrategy.SELLER_SET, List.of("https://example.com/img1.jpg"), Map.of()
        );

        when(productRepository.countBySellerIdAndStoreIdIsNullAndStatusIn(eq(sellerId), anySet())).thenReturn(5L);
        when(productRepository.save(any(Product.class))).thenReturn(sampleProduct);

        ProductResponse expectedResponse = mock(ProductResponse.class);
        when(productMapper.toResponse(sampleProduct)).thenReturn(expectedResponse);

        // Act
        ProductResponse response = productService.create(auth, request);

        // Assert
        assertThat(response).isNotNull();
        verify(rateLimiter).check(RateLimitPolicy.PRODUCT_CREATE, sellerId.toString());
        verify(categoryService).validateProductCategory(categoryId);
        verify(productRepository).save(any(Product.class));
    }

    @Test
    void createLinksConfirmedFileIdsAndPublicBuyerGetsTemporaryMediaUrl() {
        UUID fileId = UUID.randomUUID();
        Authentication seller = mockAuth(sellerId);
        CreateProductRequest create = new CreateProductRequest(null, categoryId, "ThinkPad", "desc",
                BigDecimal.valueOf(100000), ProductCondition.USED, PricingStrategy.SELLER_SET,
                null, Map.of(), List.of(fileId));
        when(productRepository.countBySellerIdAndStoreIdIsNullAndStatusIn(eq(sellerId), anySet())).thenReturn(0L);
        when(productRepository.save(any(Product.class))).thenAnswer(inv -> inv.getArgument(0));
        when(productMapper.toResponse(any(Product.class))).thenAnswer(inv -> {
            Product product = inv.getArgument(0);
            return new ProductResponse(product.getId(), product.getSellerId(), product.getStoreId(),
                    product.getCategoryId(), product.getTitle(), product.getDescription(), product.getPrice(),
                    product.getCondition(), product.getStatus(), product.getPricingStrategy(), product.getImages(),
                    product.getAttributes(), product.getCreatedAt(), null, product.getVersion(),
                    product.getImageFileIds(), List.of());
        });
        productService.create(seller, create);
        verify(fileStorageService).validateAndLinkFiles(List.of(fileId), sellerId, FilePurpose.PRODUCT_IMAGE);

        sampleProduct.setImageFileIds(List.of(fileId));
        Authentication buyer = mockAuth(UUID.randomUUID());
        when(productRepository.findByIdAndStatusNot(productId, ProductStatus.DELETED)).thenReturn(Optional.of(sampleProduct));
        when(productRepository.exists((Specification<com.moldy.moldymarket.product.entity.Product>) any()))
                .thenReturn(true);
        when(productMapper.toPublicResponse(sampleProduct)).thenReturn(new ProductResponse(productId, sellerId,
                null, categoryId, sampleProduct.getTitle(), sampleProduct.getDescription(), sampleProduct.getPrice(),
                sampleProduct.getCondition(), sampleProduct.getStatus(), sampleProduct.getPricingStrategy(),
                List.of(), Map.of(), sampleProduct.getCreatedAt(), null, null, List.of(fileId), List.of()));
        var media = new com.moldy.moldymarket.common.storage.dto.response.MediaViewResponse(
                fileId, "VIDEO", "video/mp4", "clip.mp4", "https://signed.test/video", 300);
        when(fileStorageService.getMediaViews(List.of(fileId))).thenReturn(List.of(media));

        ProductResponse response = productService.getById(buyer, productId);
        assertThat(response.media()).containsExactly(media);
    }

    @Test
    void createsPendingListingAndAppraisalForTheSameProduct() {
        UUID storeId = UUID.randomUUID();
        Authentication auth = mockAuth(sellerId);
        CreateProductRequest request = new CreateProductRequest(
                storeId, categoryId, "ThinkPad T14", "Laptop for appraisal", BigDecimal.TEN,
                ProductCondition.USED, PricingStrategy.SELLER_SET, List.of("https://example.test/laptop.jpg"),
                Map.of(), null, true, true);
        when(productRepository.save(any(Product.class))).thenAnswer(call -> call.getArgument(0));
        when(productMapper.toResponse(any(Product.class))).thenReturn(mock(ProductResponse.class));

        productService.create(auth, request);

        ArgumentCaptor<Product> listing = ArgumentCaptor.forClass(Product.class);
        verify(productRepository).save(listing.capture());
        assertThat(listing.getValue().getStatus()).isEqualTo(ProductStatus.PENDING_APPRAISAL);
        verify(storeAccessGuard).requireStoreAccess(storeId, sellerId, PermissionConstants.APPRAISAL_REQUEST_CREATE);
        verify(appraisalRequestService).createForPendingListing(listing.getValue());
    }

    @Test
    @DisplayName("should throw PRICING_STRATEGY_NOT_SUPPORTED when strategy is not SELLER_SET")
    void should_throwPricingStrategyNotSupported_when_strategyNotSellerSet() {
        // Arrange
        Authentication auth = mockAuth(sellerId);
        CreateProductRequest request = new CreateProductRequest(
                null, categoryId, "ThinkPad T14", "Great laptop",
                BigDecimal.valueOf(15000000), ProductCondition.LIKE_NEW,
                PricingStrategy.AUTO_PRICING, null, null
        );

        // Act & Assert
        assertThatThrownBy(() -> productService.create(auth, request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PRICING_STRATEGY_NOT_SUPPORTED);

        verify(productRepository, never()).save(any());
    }

    @Test
    @DisplayName("should throw PRODUCT_LIMIT_REACHED when personal listings reach maximum")
    void should_throwProductLimitReached_when_personalLimitExceeded() {
        // Arrange
        Authentication auth = mockAuth(sellerId);
        CreateProductRequest request = new CreateProductRequest(
                null, categoryId, "Laptop", "desc",
                BigDecimal.valueOf(1000000), ProductCondition.USED,
                PricingStrategy.SELLER_SET, null, null
        );

        when(productRepository.countBySellerIdAndStoreIdIsNullAndStatusIn(eq(sellerId), anySet())).thenReturn(200L);

        // Act & Assert
        assertThatThrownBy(() -> productService.create(auth, request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PRODUCT_LIMIT_REACHED);

        verify(productRepository, never()).save(any());
    }

    @Test
    @DisplayName("should check store access when creating product for store")
    void should_checkStoreAccess_when_storeProductCreated() {
        // Arrange
        UUID storeId = UUID.randomUUID();
        Authentication auth = mockAuth(sellerId);
        CreateProductRequest request = new CreateProductRequest(
                storeId, categoryId, "Store Laptop", "desc",
                BigDecimal.valueOf(1000000), ProductCondition.USED,
                PricingStrategy.SELLER_SET, null, null
        );

        when(productRepository.countByStoreIdAndStatusIn(eq(storeId), anySet())).thenReturn(10L);
        when(productRepository.save(any(Product.class))).thenReturn(sampleProduct);
        when(productMapper.toResponse(sampleProduct)).thenReturn(mock(ProductResponse.class));

        // Act
        productService.create(auth, request);

        // Assert
        verify(storeAccessGuard).requireStoreAccess(storeId, sellerId, PermissionConstants.PRODUCT_CREATE);
    }

    @Test
    @DisplayName("should assign store owner as product sellerId when staff creates a store product")
    void should_assignStoreOwnerAsSeller_when_staffCreatesStoreProduct() {
        UUID storeId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        UUID imageFileId = UUID.randomUUID();
        Store store = new Store(ownerId, "Tech Shop", "desc", "123 Le Loi");
        ReflectionTestUtils.setField(store, "id", storeId);

        Authentication staffAuth = mockAuth(staffId);
        CreateProductRequest request = new CreateProductRequest(
                storeId, categoryId, "Staff Posted Laptop", "desc",
                BigDecimal.valueOf(2000000), ProductCondition.USED,
                PricingStrategy.SELLER_SET, null, null, List.of(imageFileId), null, null, null
        );

        when(storeAccessGuard.requireStoreAccess(storeId, staffId, PermissionConstants.PRODUCT_CREATE))
                .thenReturn(store);
        when(productRepository.countByStoreIdAndStatusIn(eq(storeId), anySet())).thenReturn(0L);
        when(productRepository.save(any(Product.class))).thenAnswer(inv -> inv.getArgument(0));
        when(productMapper.toResponse(any(Product.class))).thenReturn(mock(ProductResponse.class));

        productService.create(staffAuth, request);

        ArgumentCaptor<Product> captor = ArgumentCaptor.forClass(Product.class);
        verify(productRepository).save(captor.capture());
        assertThat(captor.getValue().getSellerId()).isEqualTo(ownerId);
        assertThat(captor.getValue().getStoreId()).isEqualTo(storeId);
        verify(fileStorageService).validateAndLinkFiles(List.of(imageFileId), staffId, FilePurpose.PRODUCT_IMAGE);
    }

    @Test
    @DisplayName("should update product successfully when caller is owner and version matches")
    void should_updateProduct_when_callerIsOwnerAndVersionMatches() {
        // Arrange
        Authentication auth = mockAuth(sellerId);
        UpdateProductRequest request = new UpdateProductRequest(
                "Updated Title", "Updated Desc", BigDecimal.valueOf(16000000),
                ProductCondition.LIKE_NEW, null, null, 1L
        );

        when(productRepository.findByIdAndStatusNot(productId, ProductStatus.DELETED))
                .thenReturn(Optional.of(sampleProduct));
        when(productMapper.toResponse(sampleProduct)).thenReturn(mock(ProductResponse.class));

        // Act
        ProductResponse response = productService.update(auth, productId, request);

        // Assert
        assertThat(response).isNotNull();
        assertThat(sampleProduct.getTitle()).isEqualTo("Updated Title");
        assertThat(sampleProduct.getPrice()).isEqualByComparingTo(BigDecimal.valueOf(16000000));
    }

    @Test
    @DisplayName("should update allowOffer flag when provided in update request")
    void should_updateAllowOffer_when_flagProvided() {
        Authentication auth = mockAuth(sellerId);
        UpdateProductRequest request = new UpdateProductRequest(
                null, null, null, null, null, null, 1L, null, false
        );

        when(productRepository.findByIdAndStatusNot(productId, ProductStatus.DELETED))
                .thenReturn(Optional.of(sampleProduct));
        when(productMapper.toResponse(sampleProduct)).thenReturn(mock(ProductResponse.class));

        productService.update(auth, productId, request);

        assertThat(sampleProduct.isAllowOffer()).isFalse();
    }

    @Test
    @DisplayName("should throw CONCURRENT_MODIFICATION when version mismatch")
    void should_throwConcurrentModification_when_versionMismatch() {
        // Arrange
        Authentication auth = mockAuth(sellerId);
        UpdateProductRequest request = new UpdateProductRequest(
                "Updated Title", null, null, null, null, null, 999L
        );

        when(productRepository.findByIdAndStatusNot(productId, ProductStatus.DELETED))
                .thenReturn(Optional.of(sampleProduct));

        // Act & Assert
        assertThatThrownBy(() -> productService.update(auth, productId, request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.CONCURRENT_MODIFICATION);
    }

    @Test
    @DisplayName("should throw PRODUCT_ACCESS_DENIED when caller is not product owner")
    void should_throwProductAccessDenied_when_callerNotOwner() {
        // Arrange
        UUID strangerId = UUID.randomUUID();
        Authentication auth = mockAuth(strangerId);
        UpdateProductRequest request = new UpdateProductRequest(
                "Hacked Title", null, null, null, null, null, 1L
        );

        when(productRepository.findByIdAndStatusNot(productId, ProductStatus.DELETED))
                .thenReturn(Optional.of(sampleProduct));

        // Act & Assert
        assertThatThrownBy(() -> productService.update(auth, productId, request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PRODUCT_ACCESS_DENIED);
    }

    @Test
    @DisplayName("should change status to HIDDEN when product is ACTIVE")
    void should_changeStatus_when_productIsActive() {
        // Arrange
        Authentication auth = mockAuth(sellerId);
        when(productRepository.findByIdAndStatusNot(productId, ProductStatus.DELETED))
                .thenReturn(Optional.of(sampleProduct));

        // Act
        productService.changeStatus(auth, productId, ProductStatus.HIDDEN);

        // Assert
        assertThat(sampleProduct.getStatus()).isEqualTo(ProductStatus.HIDDEN);
    }

    @Test
    @DisplayName("should throw PRODUCT_STATUS_NOT_ALLOWED when seller sets non-settable status")
    void should_throwProductStatusNotAllowed_when_statusNotSettableBySeller() {
        // Arrange
        Authentication auth = mock(Authentication.class);

        // Act & Assert
        assertThatThrownBy(() -> productService.changeStatus(auth, productId, ProductStatus.SOLD))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PRODUCT_STATUS_NOT_ALLOWED);
    }

    @Test
    @DisplayName("should soft delete product by setting status to DELETED")
    void should_softDeleteProduct_when_ownerInvokes() {
        // Arrange
        Authentication auth = mockAuth(sellerId);
        when(productRepository.findByIdAndStatusNot(productId, ProductStatus.DELETED))
                .thenReturn(Optional.of(sampleProduct));

        // Act
        productService.softDelete(auth, productId);

        // Assert
        assertThat(sampleProduct.getStatus()).isEqualTo(ProductStatus.DELETED);
    }

    @Test
    void cannotHideAProductHeldByAnUnpaidCheckout() {
        var auth = mockAuth(sellerId);
        sampleProduct.reserveForCheckout(UUID.randomUUID(), null, java.time.Instant.now());
        when(productRepository.findByIdAndStatusNot(productId, ProductStatus.DELETED))
                .thenReturn(Optional.of(sampleProduct));
        assertThatThrownBy(() -> productService.changeStatus(auth, productId, ProductStatus.HIDDEN))
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PRODUCT_RESERVED);
        assertThat(sampleProduct.getStatus()).isEqualTo(ProductStatus.ACTIVE);
    }

    @Test
    void cannotDeleteAProductHeldByAnUnpaidCheckout() {
        var auth = mockAuth(sellerId);
        sampleProduct.reserveForCheckout(UUID.randomUUID(), null, java.time.Instant.now());
        when(productRepository.findByIdAndStatusNot(productId, ProductStatus.DELETED))
                .thenReturn(Optional.of(sampleProduct));
        assertThatThrownBy(() -> productService.softDelete(auth, productId))
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PRODUCT_RESERVED);
        assertThat(sampleProduct.getStatus()).isEqualTo(ProductStatus.ACTIVE);
    }

    @Test
    @DisplayName("should remove product with admin reason and restore it")
    void should_removeAndRestoreProduct_when_adminInvoked() {
        // Arrange
        UUID adminId = UUID.randomUUID();
        Authentication auth = mockAuth(adminId);
        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.of(sampleProduct));
        when(productMapper.toResponse(sampleProduct)).thenReturn(mock(ProductResponse.class));

        // Act: Remove
        productService.removeProduct(auth, productId, new RemoveProductRequest("Violates policy"));

        // Assert removed
        assertThat(sampleProduct.getStatus()).isEqualTo(ProductStatus.REMOVED);
        assertThat(sampleProduct.getRemovalReason()).isEqualTo("Violates policy");

        // Act: Restore
        productService.restoreProduct(productId);

        // Assert restored
        assertThat(sampleProduct.getStatus()).isEqualTo(ProductStatus.ACTIVE);
        assertThat(sampleProduct.getRemovalReason()).isNull();
        verify(productRepository, times(2)).findByIdForUpdate(productId);
    }

    @Test
    @DisplayName("should restore REMOVED product to ACTIVE using pessimistic lock")
    void should_restoreProduct_when_statusIsRemoved() {
        sampleProduct.remove(UUID.randomUUID(), "Spam");
        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.of(sampleProduct));
        when(productMapper.toResponse(sampleProduct)).thenReturn(mock(ProductResponse.class));

        ProductResponse response = productService.restoreProduct(productId);

        assertThat(response).isNotNull();
        assertThat(sampleProduct.getStatus()).isEqualTo(ProductStatus.ACTIVE);
        assertThat(sampleProduct.getRemovalReason()).isNull();
        verify(productRepository).findByIdForUpdate(productId);
        verify(productRepository, never()).findByIdAndStatusNot(any(), any());
    }

    @ParameterizedTest
    @EnumSource(value = ProductStatus.class, names = {"ACTIVE", "HIDDEN", "SOLD"})
    @DisplayName("should throw PRODUCT_NOT_REMOVED when restoring a non-removed product")
    void should_throwProductNotRemoved_when_restoringNonRemovedProduct(ProductStatus status) {
        sampleProduct.changeStatus(status);
        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.of(sampleProduct));

        assertThatThrownBy(() -> productService.restoreProduct(productId))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PRODUCT_NOT_REMOVED);
        assertThat(sampleProduct.getStatus()).isEqualTo(status);
    }

    @Test
    @DisplayName("should throw PRODUCT_NOT_FOUND when restoring a deleted product")
    void should_throwProductNotFound_when_restoringDeletedProduct() {
        sampleProduct.changeStatus(ProductStatus.DELETED);
        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.of(sampleProduct));

        assertThatThrownBy(() -> productService.restoreProduct(productId))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PRODUCT_NOT_FOUND);
    }

    @Test
    @DisplayName("should throw PRODUCT_NOT_FOUND when restoring a missing product")
    void should_throwProductNotFound_when_restoringMissingProduct() {
        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> productService.restoreProduct(productId))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PRODUCT_NOT_FOUND);
    }

    @ParameterizedTest
    @EnumSource(value = ProductStatus.class, names = {"HIDDEN", "SOLD"})
    @DisplayName("should leave hidden and sold products unchanged when removal is requested")
    void should_rejectRemoval_when_statusIsNotActive(ProductStatus status) {
        sampleProduct.changeStatus(status);
        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.of(sampleProduct));

        assertThatThrownBy(() -> productService.removeProduct(
                null, productId, new RemoveProductRequest("Violates policy")))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PRODUCT_STATUS_LOCKED);
        assertThat(sampleProduct.getStatus()).isEqualTo(status);
    }

    @Test
    @DisplayName("should keep a reserved product active when removal is requested")
    void should_rejectRemoval_when_productIsReserved() {
        sampleProduct.reserveForCheckout(UUID.randomUUID(), null, Instant.now());
        when(productRepository.findByIdForUpdate(productId)).thenReturn(Optional.of(sampleProduct));

        assertThatThrownBy(() -> productService.removeProduct(
                null, productId, new RemoveProductRequest("Violates policy")))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PRODUCT_RESERVED);
        assertThat(sampleProduct.getStatus()).isEqualTo(ProductStatus.ACTIVE);
    }

    @Test
    @DisplayName("should return removed products for the moderation filter")
    void should_listModerationProducts_when_statusIsRemoved() {
        sampleProduct.remove(UUID.randomUUID(), "Violates policy");
        var pageable = PageRequest.of(0, 20);
        var mapped = mock(ProductResponse.class);
        when(productRepository.findByStatusIn(Set.of(ProductStatus.REMOVED), pageable))
                .thenReturn(new PageImpl<>(List.of(sampleProduct), pageable, 1));
        when(productMapper.toResponse(sampleProduct)).thenReturn(mapped);

        var result = productService.getModerationProducts(ProductStatus.REMOVED, pageable);

        assertThat(result.content()).containsExactly(mapped);
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.totalElements()).isEqualTo(1L);
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("should filter moderation products by status and escaped keyword on title")
    void should_listModerationProducts_when_statusAndKeywordProvided() {
        sampleProduct.remove(UUID.randomUUID(), "Violates policy");
        var pageable = PageRequest.of(0, 20);
        var mapped = mock(ProductResponse.class);
        when(productRepository.findAll(any(Specification.class), eq(pageable)))
                .thenReturn(new PageImpl<>(List.of(sampleProduct), pageable, 1));
        when(productMapper.toResponse(sampleProduct)).thenReturn(mapped);

        var result = productService.getModerationProducts(ProductStatus.REMOVED, " Think_Pad% ", pageable);

        assertThat(result.content()).containsExactly(mapped);
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.totalElements()).isEqualTo(1L);

        ArgumentCaptor<Specification<Product>> specCaptor = ArgumentCaptor.forClass(Specification.class);
        verify(productRepository).findAll(specCaptor.capture(), eq(pageable));
        verify(productRepository, never()).findByStatusIn(any(), any());

        Root<Product> root = mock(Root.class);
        CriteriaQuery<?> query = mock(CriteriaQuery.class);
        CriteriaBuilder cb = mock(CriteriaBuilder.class);
        Path<Object> statusPath = mock(Path.class);
        Path<String> titlePath = mock(Path.class);
        Expression<String> lowerTitle = mock(Expression.class);
        Predicate statusPredicate = mock(Predicate.class);
        Predicate keywordPredicate = mock(Predicate.class);
        Predicate combinedPredicate = mock(Predicate.class);

        when(root.get("status")).thenReturn(statusPath);
        when(statusPath.in(Set.of(ProductStatus.REMOVED))).thenReturn(statusPredicate);
        when(root.<String>get("title")).thenReturn(titlePath);
        when(cb.lower(titlePath)).thenReturn(lowerTitle);
        when(cb.like(lowerTitle, "%think\\_pad\\%%", '\\')).thenReturn(keywordPredicate);
        when(cb.and(statusPredicate, keywordPredicate)).thenReturn(combinedPredicate);

        Predicate built = specCaptor.getValue().toPredicate(root, query, cb);

        assertThat(built).isSameAs(combinedPredicate);
        verify(cb).like(lowerTitle, "%think\\_pad\\%%", '\\');
    }

    @Test
    @DisplayName("should throw INVALID_REQUEST when moderation status is DELETED")
    void should_throwInvalidRequest_when_moderationStatusIsDeleted() {
        var pageable = PageRequest.of(0, 20);

        assertThatThrownBy(() -> productService.getModerationProducts(ProductStatus.DELETED, "laptop", pageable))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_REQUEST);
    }

}
