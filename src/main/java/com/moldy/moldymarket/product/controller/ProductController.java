package com.moldy.moldymarket.product.controller;

import com.moldy.moldymarket.common.ratelimit.RateLimitPolicy;
import com.moldy.moldymarket.common.ratelimit.RateLimiter;
import com.moldy.moldymarket.common.response.ApiResponse;
import com.moldy.moldymarket.common.response.PagedResponse;
import com.moldy.moldymarket.product.dto.*;
import com.moldy.moldymarket.product.entity.ProductStatus;
import com.moldy.moldymarket.product.service.ProductSearchService;
import com.moldy.moldymarket.product.service.ProductService;
import com.moldy.moldymarket.security.PermissionConstants;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import io.swagger.v3.oas.annotations.Operation;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/products")
@RequiredArgsConstructor
@Slf4j
public class ProductController {

    private final ProductService productService;
    private final ProductSearchService productSearchService;
    private final RateLimiter rateLimiter;

    @PreAuthorize("hasAuthority('" + PermissionConstants.PRODUCT_CREATE + "')")
    @PostMapping
    @Operation(summary = "Create product", description = "For uploaded media send imageFileIds returned by confirm. Media links are owner-checked, AVAILABLE and purpose PRODUCT_IMAGE. Response media contains {id, mediaType, contentType, fileName, viewUrl, expiresIn}; viewUrl is temporary.")
    public ResponseEntity<ApiResponse<ProductResponse>> create(Authentication authentication,
                                                               @Valid @RequestBody CreateProductRequest request) {
        log.info("Create product endpoint reached");
        log.info("User: {}", authentication.getName());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(productService.create(authentication, request)));
    }

    @PreAuthorize("hasAuthority('" + PermissionConstants.PRODUCT_MANAGE_OWN + "')")
    @PutMapping("/{id}")
    @Operation(summary = "Update product", description = "Use imageFileIds to replace uploaded media; legacy images URLs remain supported. Response view URLs expire and are regenerated when reading the product.")
    public ResponseEntity<ApiResponse<ProductResponse>> update(Authentication authentication,
                                                               @PathVariable UUID id,
                                                               @Valid @RequestBody UpdateProductRequest request) {
        return ResponseEntity.ok(ApiResponse.success(productService.update(authentication, id, request)));
    }

    @PreAuthorize("hasAuthority('" + PermissionConstants.PRODUCT_MANAGE_OWN + "')")
    @PatchMapping("/{id}/status")
    public ResponseEntity<ApiResponse<Void>> changeStatus(Authentication authentication,
                                                          @PathVariable UUID id,
                                                          @RequestParam ProductStatus status) {
        productService.changeStatus(authentication, id, status);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PreAuthorize("hasAuthority('" + PermissionConstants.PRODUCT_MANAGE_OWN + "')")
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(Authentication authentication, @PathVariable UUID id) {
        productService.softDelete(authentication, id);
        return ResponseEntity.noContent().build();
    }

    // Public
    @GetMapping
    @Operation(summary = "Search public products", description = "Only publicly visible products are returned. Their media view URLs are short-lived presigned GET URLs.")
    public ResponseEntity<ApiResponse<PagedResponse<ProductResponse>>> search(
            ProductFilterRequest filter,
            @PageableDefault(size = 20, sort = "createdAt") Pageable pageable) {
        return ResponseEntity.ok(ApiResponse.success(productService.search(filter, pageable)));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Product detail", description = "Visibility and seller permissions are checked before short-lived media URLs are created.")
    public ResponseEntity<ApiResponse<ProductResponse>> getById(Authentication authentication, @PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success(productService.getById(authentication, id)));
    }

    @PreAuthorize("hasAuthority('" + PermissionConstants.PRODUCT_MODERATE + "')")
    @PutMapping("/{id}/remove")
    public ResponseEntity<ApiResponse<ProductResponse>> remove(Authentication authentication,
                                                               @PathVariable UUID id,
                                                               @Valid @RequestBody RemoveProductRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Product removed",
                productService.removeProduct(authentication, id, request)));
    }

    @PreAuthorize("hasAuthority('" + PermissionConstants.PRODUCT_MODERATE + "')")
    @PutMapping("/{id}/restore")
    public ResponseEntity<ApiResponse<ProductResponse>> restore(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponse.success("Product restored",
                productService.restoreProduct(id)));
    }

    @GetMapping("/me")
    public ResponseEntity<ApiResponse<PagedResponse<ProductResponse>>> getMyProducts(
            Authentication authentication,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                productService.getMyProducts(authentication, pageable)
        ));
    }

    @GetMapping("/search")
    public ResponseEntity<ApiResponse<ProductSearchResponse>> search(
            @Valid ProductSearchRequest request, Pageable pageable, HttpServletRequest httpServletRequest) {
        rateLimiter.check(RateLimitPolicy.SEARCH_PER_IP, httpServletRequest.getRemoteAddr());
        return ResponseEntity.ok(ApiResponse.success(productSearchService.search(request, pageable)));
    }

    @GetMapping("/suggest")
    public ResponseEntity<ApiResponse<List<String>>> suggest(
            @RequestParam(required = false) String q, HttpServletRequest httpServletRequest) {
                rateLimiter.check(RateLimitPolicy.SUGGEST_PER_IP, httpServletRequest.getRemoteAddr());
                return ResponseEntity.ok(ApiResponse.success(productSearchService.suggest(q)));
    }

    @GetMapping("/admin")
    @PreAuthorize("hasAuthority('" + PermissionConstants.PRODUCT_MODERATE + "')")
    public ResponseEntity<ApiResponse<PagedResponse<ProductResponse>>> getAdminProducts(
            @RequestParam(required = false) ProductStatus status,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) UUID storeId,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC)
            Pageable pageable) {
        return ResponseEntity.ok(
                ApiResponse.success(productService.getModerationProducts(status, keyword, storeId, pageable)));
    }

}
