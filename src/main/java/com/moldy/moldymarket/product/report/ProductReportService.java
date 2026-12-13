package com.moldy.moldymarket.product.report;

import com.moldy.moldymarket.adminaudit.AdminAuditEntry.Action;
import com.moldy.moldymarket.adminaudit.AdminAuditService;
import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.response.PagedResponse;
import com.moldy.moldymarket.config.CurrentUser;
import com.moldy.moldymarket.product.dto.RemoveProductRequest;
import com.moldy.moldymarket.product.entity.ProductStatus;
import com.moldy.moldymarket.product.repository.ProductRepository;
import com.moldy.moldymarket.product.repository.ProductSpecifications;
import com.moldy.moldymarket.product.service.ProductService;
import com.moldy.moldymarket.store.service.StoreAccessGuard;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.moldy.moldymarket.product.report.ProductReport.Status.*;

@Service
@RequiredArgsConstructor
public class ProductReportService {
    private final ProductReportRepository reports;
    private final ProductRepository products;
    private final ProductService productService;
    private final StoreAccessGuard storeAccess;
    private final CurrentUser currentUser;
    private final AdminAuditService audit;

    @Transactional
    public Item submit(UUID productId, Submission request) {
        UUID reporter = currentUser.findCurrentUser().getId();
        var product = products.findByIdForUpdate(productId)
                .filter(item -> item.getStatus() == ProductStatus.ACTIVE)
                .orElseThrow(() -> new AppException(ErrorCode.PRODUCT_NOT_FOUND));
        if (!products.exists(ProductSpecifications.hasId(productId).and(ProductSpecifications.sellerAndStoreVisible()))) {
            throw new AppException(ErrorCode.PRODUCT_NOT_FOUND);
        }
        if (reporter.equals(product.getSellerId())
                || (product.belongsToStore() && storeAccess.isStoreMember(product.getStoreId(), reporter))) {
            throw new AppException(ErrorCode.PRODUCT_REPORT_OWN);
        }
        if (reports.existsByProductIdAndReporterIdAndStatus(productId, reporter, PENDING)) {
            throw new AppException(ErrorCode.PRODUCT_REPORT_DUPLICATE);
        }
        String detail = request.detail() == null || request.detail().isBlank() ? null : request.detail().trim();
        if (request.reason() == ProductReport.Reason.OTHER && detail == null) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Provide detail for the Other reason");
        }
        return Item.from(reports.save(new ProductReport(productId, product.getTitle(), reporter, request.reason(), detail)));
    }

    @Transactional(readOnly = true)
    public PagedResponse<Item> mine(Pageable pageable) {
        var ordered = ordered(pageable);
        return response(reports.findByReporterId(currentUser.findCurrentUser().getId(), ordered), ordered);
    }

    @Transactional(readOnly = true)
    public PagedResponse<Item> queue(ProductReport.Status status, Pageable pageable) {
        var ordered = ordered(pageable);
        return response(status == null ? reports.findAll(ordered) : reports.findByStatus(status, ordered), ordered);
    }

    @Transactional
    public Item resolve(Authentication authentication, UUID id, Decision decision) {
        var report = reports.findForUpdate(id).orElseThrow(() -> new AppException(ErrorCode.PRODUCT_REPORT_NOT_FOUND));
        if (report.getStatus() != PENDING) {
            throw new AppException(ErrorCode.PRODUCT_REPORT_RESOLVED);
        }
        if (decision.status() == PENDING) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }
        String resolution = decision.resolution().trim();
        if (decision.status() == REMOVED) {
            var product = products.findByIdForUpdate(report.getProductId());
            if (product.isEmpty() || product.get().getStatus() != ProductStatus.REMOVED) {
                productService.removeProduct(authentication, report.getProductId(), new RemoveProductRequest(resolution));
            }
        }
        report.resolve(decision.status(), resolution);
        audit.record(decision.status() == REMOVED ? Action.PRODUCT_REPORT_REMOVE : Action.PRODUCT_REPORT_DISMISS,
                id, PENDING, report.getStatus());
        return Item.from(report);
    }

    private PageRequest ordered(Pageable pageable) {
        return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                Sort.by(Sort.Direction.DESC, "createdAt", "id"));
    }

    private PagedResponse<Item> response(Page<ProductReport> page, Pageable pageable) {
        List<Item> items = page.stream().map(Item::from).toList();
        return PagedResponse.of(page, items, pageable);
    }

    public record Submission(@NotNull ProductReport.Reason reason, @Size(max = 500) String detail) {}

    public record Decision(@NotNull ProductReport.Status status, @NotBlank @Size(max = 500) String resolution) {}

    public record Item(UUID id, UUID productId, String productTitle, ProductReport.Reason reason,
                       String detail, ProductReport.Status status, Instant createdAt,
                       Instant resolvedAt, String resolution) {
        static Item from(ProductReport report) {
            return new Item(report.getId(), report.getProductId(), report.getProductTitle(), report.getReason(),
                    report.getDetail(), report.getStatus(), report.getCreatedAt(), report.getResolvedAt(),
                    report.getResolution());
        }
    }
}
