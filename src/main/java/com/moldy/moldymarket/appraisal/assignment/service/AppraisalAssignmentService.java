package com.moldy.moldymarket.appraisal.assignment.service;

import com.moldy.moldymarket.appraisal.application.entity.AppraiserApplication;
import com.moldy.moldymarket.appraisal.application.enums.AppraiserApplicationStatus;
import com.moldy.moldymarket.appraisal.application.repository.AppraiserApplicationRepository;
import com.moldy.moldymarket.appraisal.assignment.dto.request.SelectAppraiserDto;
import com.moldy.moldymarket.appraisal.assignment.dto.response.AppraisalAssignmentResponse;
import com.moldy.moldymarket.appraisal.assignment.entity.AppraisalAssignment;
import com.moldy.moldymarket.appraisal.assignment.enums.AppraisalSourceType;
import com.moldy.moldymarket.appraisal.assignment.event.AppraisalAssignedEvent;
import com.moldy.moldymarket.appraisal.assignment.mapper.AppraisalAssignmentMapper;
import com.moldy.moldymarket.appraisal.assignment.repository.AppraisalAssignmentRepository;
import com.moldy.moldymarket.appraisal.invitation.entity.AppraisalInvitation;
import com.moldy.moldymarket.appraisal.invitation.repository.AppraisalInvitationRepository;
import com.moldy.moldymarket.appraisal.report.entity.AppraisalReport;
import com.moldy.moldymarket.appraisal.report.repository.AppraisalReportRepository;
import com.moldy.moldymarket.appraisal.request.entity.AppraisalRequest;
import com.moldy.moldymarket.appraisal.request.entity.AppraisalRequestStatus;
import com.moldy.moldymarket.appraisal.request.repository.AppraisalRequestRepository;
import com.moldy.moldymarket.appraisal.request.service.AppraisalRequestService;
import com.moldy.moldymarket.appraiser.entity.Appraiser;
import com.moldy.moldymarket.appraiser.entity.AppraiserCategory;
import com.moldy.moldymarket.appraiser.repository.AppraiserCategoryRepository;
import com.moldy.moldymarket.appraiser.repository.AppraiserRepository;
import com.moldy.moldymarket.category.entity.Category;
import com.moldy.moldymarket.category.repository.CategoryRepository;
import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.storage.dto.response.MediaViewResponse;
import com.moldy.moldymarket.common.storage.service.FileStorageService;
import com.moldy.moldymarket.product.entity.Product;
import com.moldy.moldymarket.product.entity.ProductStatus;
import com.moldy.moldymarket.product.repository.ProductRepository;
import com.moldy.moldymarket.security.PermissionConstants;
import com.moldy.moldymarket.store.service.StoreAccessGuard;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AppraisalAssignmentService {

    private final AppraisalAssignmentRepository assignmentRepository;
    private final AppraisalRequestRepository requestRepository;
    private final AppraiserApplicationRepository applicationRepository;
    private final AppraisalInvitationRepository invitationRepository;
    private final AppraisalAssignmentMapper assignmentMapper;
    private final AppraisalRequestService requestService;
    private final ProductRepository productRepository;
    private final StoreAccessGuard storeAccessGuard;
    private final AppraiserRepository appraiserRepository;
    private final AppraiserCategoryRepository appraiserCategoryRepository;
    private final CategoryRepository categoryRepository;
    private final UserRepository userRepository;
    private final AppraisalReportRepository reportRepository;
    private final FileStorageService fileStorageService;

    private final AppraisalConversationService conversationService;
    private final ApplicationEventPublisher events;

    @Transactional
    public AppraisalAssignmentResponse claim(UUID requestId, UUID appraiserId) {
        AppraisalRequest request = requestRepository.findByIdForUpdate(requestId)
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND));
        if (!request.isOpen() || (request.getDeadline() != null && !request.getDeadline().isAfter(Instant.now()))) {
            throw new AppException(ErrorCode.DATA_CONFLICT, "The appraisal request is no longer open");
        }
        var product = productRepository.findById(request.getListingId())
                .filter(listing -> listing.getStatus() == ProductStatus.PENDING_APPRAISAL && listing.belongsToStore())
                .orElseThrow(() -> new AppException(ErrorCode.DATA_CONFLICT, "This request does not support direct claim"));
        requestService.lockShopForNewAppraisal(product.getStoreId());
        AppraisalAssignment assignment = new AppraisalAssignment(
                requestId, request.getSellerId(), appraiserId, null, null,
                AppraisalSourceType.DIRECT_CLAIM, BigDecimal.ZERO);
        return createAssignment(request, assignment, null, appraiserId);
    }

  
    @Transactional
    public AppraisalAssignmentResponse selectAppraiser(UUID requestId, UUID sellerId, SelectAppraiserDto dto) {
        AppraisalRequest request = findRequestForUpdate(requestId);

        // Use isSellerSide so store staff with APPRAISAL_REQUEST_CREATE permission can also select.
        if (!requestService.isSellerSide(request, sellerId)) {
            throw new AppException(ErrorCode.STORE_ACCESS_DENIED,
                    "You are not authorised to select an appraiser for this request");
        }
        validateRequestOpen(request);

        AppraiserApplication application = applicationRepository
                .findById(dto.applicationId())
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND,
                        "Appraiser application not found"));

        validateApplication(application, requestId);

        if (application.getStatus() != AppraiserApplicationStatus.PENDING) {
            throw new AppException(ErrorCode.DATA_CONFLICT,
                    "Application is no longer available");
        }

        AppraisalAssignment assignment = new AppraisalAssignment(
                request.getId(),
                request.getSellerId(),
                application.getAppraiserId(),
                application.getId(),
                null,
                AppraisalSourceType.APPRAISER_APPLICATION,
                application.getProposedFee());

        AppraisalAssignmentResponse response = createAssignment(request, assignment, application, sellerId);

        // Reject all other pending applications for this request now that one has been chosen.
        rejectRemainingApplications(requestId, application.getId());

        return response;
    }

  
    @Transactional
    public AppraisalAssignmentResponse createFromInvitation(
            AppraisalInvitation invitation, UUID appraiserId) {
        AppraisalRequest request = findRequestForUpdate(
                invitation.getAppraisalRequestId());

        validateRequestOpen(request);

        if (!invitation.getAppraiserId().equals(appraiserId)) {
            throw new AppException(ErrorCode.FORBIDDEN,
                    "You are not authorized to accept this invitation");
        }

        if (assignmentRepository.existsByAppraisalRequestId(request.getId())) {
            throw new AppException(ErrorCode.DATA_CONFLICT,
                    "An assignment already exists for this request");
        }

        AppraisalAssignment assignment = new AppraisalAssignment(
                request.getId(),
                request.getSellerId(),
                appraiserId,
                null,
                invitation.getId(),
                AppraisalSourceType.SELLER_INVITATION,
                invitation.getProposedFee()
        );

        return createAssignment(request, assignment, null, appraiserId);
    }

   
    private AppraisalAssignmentResponse createAssignment(
            AppraisalRequest request, AppraisalAssignment assignment,
            AppraiserApplication application, UUID actorId) {
        if (!requestRepository.canAppraise(request.getId(), assignment.getAppraiserId())) {
            throw new AccessDeniedException("The appraiser cannot appraise this listing");
        }
        if (assignmentRepository.existsByAppraisalRequestId(request.getId())) {
            throw new AppException(ErrorCode.DATA_CONFLICT,
                    "An assignment already exists for this request");
        }
        boolean directClaim = assignment.getSourceType() == AppraisalSourceType.DIRECT_CLAIM;
        if (directClaim) {
            request.assign();
            request.start();
            assignment.start();
            try {
                UUID conversationId = conversationService.createConversation(
                        request.getSellerId(),
                        assignment.getAppraiserId()
                );
                if (conversationId != null) {
                    assignment.assignConversation(conversationId);
                }
            } catch (RuntimeException ex) {
                log.warn("Unable to initialize direct-claim conversation for request {}", request.getId(), ex);
            }
            AppraisalAssignment savedAssignment = assignmentRepository.save(assignment);
            events.publishEvent(new AppraisalAssignedEvent(
                    savedAssignment.getId(), request.getId(), request.getSellerId(),
                    savedAssignment.getAppraiserId(), actorId));
            return enrichSingle(savedAssignment);
        }
        requestService.requireApplicationWorkflow(request);

        AppraisalAssignment savedAssignment =
                assignmentRepository.save(assignment);

        // Create a private conversation between seller and appraiser.
        UUID conversationId = conversationService.createConversation(
                request.getSellerId(),
                savedAssignment.getAppraiserId()
        );

        savedAssignment.assignConversation(conversationId);

        // Update request state.
        request.assign();

        // application đã được accepted.
        if (application != null) {
            application.accept();
        }

        // Always publish the assignment event for both Workflow A (Seller Invitation accepted by
        // Appraiser) and Workflow B (Seller/store-staff selects from applications).
        // The actorId is passed through so listeners can distinguish who triggered the assignment.
        events.publishEvent(new AppraisalAssignedEvent(
                savedAssignment.getId(), request.getId(), request.getSellerId(),
                savedAssignment.getAppraiserId(), actorId));

        return enrichSingle(savedAssignment);
    }

   
    public AppraisalAssignmentResponse getById(UUID assignmentId, UUID userId) {
        AppraisalAssignment assignment = findAssignmentById(assignmentId);

        validateParticipant(assignment, userId);

        return enrichSingle(assignment);
    }

    public Page<AppraisalAssignmentResponse> getMyAssignments(
                        UUID appraiserId, Pageable pageable) {
        return enrichPage(assignmentRepository
                .findAllByAppraiserId(appraiserId, pageable));
    }

    
    public Page<AppraisalAssignmentResponse> getSellerAssignments(
                            UUID sellerId, Pageable pageable) {
        UUID storeId = storeAccessGuard.findAccessibleStoreId(sellerId, PermissionConstants.APPRAISAL_REQUEST_CREATE)
                .orElse(null);
        return enrichPage(assignmentRepository
                .findSellerAssignments(sellerId, storeId, pageable));
    }

    
    @Transactional
    public AppraisalAssignmentResponse start(
            UUID assignmentId, UUID appraiserId) {
        AppraisalAssignment assignment = findAssignmentById(assignmentId);

        validateAppraiserOwner(assignment, appraiserId);

        assignment.start();

        AppraisalRequest request = findRequestById(
                assignment.getAppraisalRequestId());

        request.start();

        return enrichSingle(assignment);
    }


    @Transactional
    public AppraisalAssignmentResponse cancel(
                        UUID assignmentId, UUID userId) {
        AppraisalAssignment assignment = assignmentRepository.findByIdForUpdate(assignmentId)
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND,
                        "Appraisal assignment not found"));

        validateParticipant(assignment, userId);

        assignment.cancel();

        AppraisalRequest request = findRequestForUpdate(
                assignment.getAppraisalRequestId());

        request.cancel();
        requestService.releasePendingListing(request);

        return enrichSingle(assignment);
    }

    private AppraisalRequest findRequestForUpdate(UUID requestId) {
        return requestRepository.findByIdForUpdate(requestId)
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND,
                        "Appraisal request not found"));
    }

    private AppraisalRequest findRequestById(UUID requestId) {
        return requestRepository.findById(requestId)
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND,
                        "Appraisal request not found"));
    }

    private AppraisalAssignment findAssignmentById(UUID assignmentId) {
        return assignmentRepository.findById(assignmentId)
                .orElseThrow(() -> new AppException(ErrorCode.RESOURCE_NOT_FOUND,
                        "Appraisal assignment not found"));
    }

    private void validateRequestOwner(
            AppraisalRequest request, UUID sellerId) {
        if (!request.isSeller(sellerId)) {
            throw new AppException(ErrorCode.STORE_ACCESS_DENIED,
                    "You are not the owner of this appraisal request");
        }
    }

    private void validateRequestOpen(AppraisalRequest request) {
        if (request.getStatus() != AppraisalRequestStatus.OPEN
                || (request.getDeadline() != null && !request.getDeadline().isAfter(Instant.now()))) {
            throw new AppException(ErrorCode.DATA_CONFLICT,
                    "Appraisal request is no longer open");
        }
    }

    private void validateApplication(
            AppraiserApplication application, UUID requestId) {
        if (!application.getAppraisalRequestId().equals(requestId)) {
            throw new AppException(ErrorCode.DATA_CONFLICT,
                    "Application does not belong to this request");
        }
    }

    private void validateParticipant(
            AppraisalAssignment assignment, UUID userId) {
        boolean isAppraiser = assignment.getAppraiserId().equals(userId);

        if (!isAppraiser && !requestService.isSellerSide(assignment.getAppraisalRequestId(), userId)) {
            throw new AccessDeniedException(
                    "You are not allowed to access this assignment");
        }
    }

    private void validateAppraiserOwner(
            AppraisalAssignment assignment, UUID appraiserId) {
        if (!assignment.getAppraiserId().equals(appraiserId)) {
            throw new AppException(ErrorCode.FORBIDDEN,
                    "You are not the assigned appraiser");
        }
    }

    /**
     * After a Seller selects one application, marks all other PENDING applications
     * for the same request as REJECTED so applicants receive accurate status.
     * The accepted application is excluded by its ID.
     */
    private void rejectRemainingApplications(UUID requestId, UUID acceptedApplicationId) {
        List<AppraiserApplication> pending = applicationRepository
                .findAllByAppraisalRequestIdAndStatus(requestId, AppraiserApplicationStatus.PENDING);
        for (AppraiserApplication app : pending) {
            if (!app.getId().equals(acceptedApplicationId)) {
                app.reject();
            }
        }
    }

    private AppraisalAssignmentResponse enrichSingle(AppraisalAssignment assignment) {
        List<AppraisalAssignmentResponse> enriched = enrichList(List.of(assignment));
        return enriched.isEmpty() ? assignmentMapper.toResponse(assignment) : enriched.get(0);
    }

    private Page<AppraisalAssignmentResponse> enrichPage(Page<AppraisalAssignment> page) {
        List<AppraisalAssignment> content = page.getContent();
        if (content.isEmpty()) {
            return page.map(assignmentMapper::toResponse);
        }
        List<AppraisalAssignmentResponse> enriched = enrichList(content);
        Map<UUID, AppraisalAssignmentResponse> byId = enriched.stream()
                .collect(Collectors.toMap(AppraisalAssignmentResponse::id, Function.identity(), (a, b) -> a));
        return page.map(item -> byId.getOrDefault(item.getId(), assignmentMapper.toResponse(item)));
    }

    private List<AppraisalAssignmentResponse> enrichList(List<AppraisalAssignment> assignments) {
        if (assignments.isEmpty()) {
            return List.of();
        }
        Set<UUID> requestIds = assignments.stream()
                .map(AppraisalAssignment::getAppraisalRequestId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<UUID, AppraisalRequest> requestsById = requestIds.isEmpty()
                ? Map.of()
                : requestRepository.findAllById(requestIds).stream()
                        .collect(Collectors.toMap(AppraisalRequest::getId, Function.identity()));

        Set<UUID> listingIds = requestsById.values().stream()
                .map(AppraisalRequest::getListingId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<UUID, Product> productsById = listingIds.isEmpty()
                ? Map.of()
                : productRepository.findAllById(listingIds).stream()
                        .filter(product -> product.getStatus() != ProductStatus.DELETED)
                        .collect(Collectors.toMap(Product::getId, Function.identity()));

        List<UUID> firstFileIds = productsById.values().stream()
                .map(Product::getImageFileIds)
                .filter(ids -> ids != null && !ids.isEmpty())
                .map(ids -> ids.get(0))
                .distinct()
                .toList();
        Map<UUID, MediaViewResponse> mediaByFileId = firstFileIds.isEmpty()
                ? Map.of()
                : fileStorageService.getMediaViews(firstFileIds).stream()
                        .collect(Collectors.toMap(MediaViewResponse::id, Function.identity(), (a, b) -> a));

        Set<UUID> appraiserUserIds = assignments.stream()
                .map(AppraisalAssignment::getAppraiserId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<UUID, User> usersById = appraiserUserIds.isEmpty()
                ? Map.of()
                : userRepository.findAllById(appraiserUserIds).stream()
                        .collect(Collectors.toMap(User::getId, Function.identity()));
        Map<UUID, Appraiser> appraisersByUserId = appraiserUserIds.isEmpty()
                ? Map.of()
                : appraiserRepository.findAllByUserIdIn(appraiserUserIds).stream()
                        .collect(Collectors.toMap(Appraiser::getUserId, Function.identity(), (a, b) -> a));

        List<UUID> appraiserProfileIds = appraisersByUserId.values().stream()
                .map(Appraiser::getId)
                .toList();
        List<AppraiserCategory> appraiserCategories = appraiserProfileIds.isEmpty()
                ? List.of()
                : appraiserCategoryRepository.findAllByAppraiserIdIn(appraiserProfileIds);
        Set<UUID> specialtyCategoryIds = appraiserCategories.stream()
                .map(AppraiserCategory::getCategoryId)
                .collect(Collectors.toSet());
        Map<UUID, Category> categoriesById = specialtyCategoryIds.isEmpty()
                ? Map.of()
                : categoryRepository.findAllById(specialtyCategoryIds).stream()
                        .collect(Collectors.toMap(Category::getId, Function.identity()));
        Map<UUID, List<String>> specialtiesByProfileId = new HashMap<>();
        for (AppraiserCategory ac : appraiserCategories) {
            Category cat = categoriesById.get(ac.getCategoryId());
            if (cat != null && cat.getName() != null) {
                specialtiesByProfileId
                        .computeIfAbsent(ac.getAppraiserId(), key -> new ArrayList<>())
                        .add(cat.getName());
            }
        }

        List<UUID> assignmentIds = assignments.stream().map(AppraisalAssignment::getId).toList();
        Map<UUID, AppraisalReport> latestReportsByAssignmentId = new HashMap<>();
        if (!assignmentIds.isEmpty()) {
            for (AppraisalReport report : reportRepository.findAllByAssignmentIdInOrderByRevisionNumberDesc(assignmentIds)) {
                latestReportsByAssignmentId.putIfAbsent(report.getAssignmentId(), report);
            }
        }

        List<AppraisalAssignmentResponse> result = new ArrayList<>(assignments.size());
        for (AppraisalAssignment assignment : assignments) {
            AppraisalAssignmentResponse base = assignmentMapper.toResponse(assignment);
            AppraisalRequest req = requestsById.get(assignment.getAppraisalRequestId());
            Product product = req != null ? productsById.get(req.getListingId()) : null;
            Appraiser appraiser = appraisersByUserId.get(assignment.getAppraiserId());
            User user = usersById.get(assignment.getAppraiserId());
            AppraisalReport latestReport = latestReportsByAssignmentId.get(assignment.getId());

            String thumbnailUrl = resolveListingThumbnail(product, mediaByFileId);
            String avatarUrl = resolveAvatar(appraiser, user);

            result.add(new AppraisalAssignmentResponse(
                    base.id(),
                    base.appraisalRequestId(),
                    base.sellerId(),
                    base.appraiserId(),
                    base.applicationId(),
                    base.invitationId(),
                    base.sourceType(),
                    base.agreedFee(),
                    base.conversationId(),
                    base.status(),
                    base.assignedAt(),
                    base.startedAt(),
                    base.completedAt(),
                    base.createdAt(),
                    base.updatedAt(),
                    appraiser != null ? appraiser.getId() : null,
                    user != null ? user.getFullName() : null,
                    avatarUrl,
                    appraiser != null ? appraiser.getAverageRating() : null,
                    appraiser != null ? appraiser.getReviewCount() : null,
                    appraiser != null ? appraiser.getTotalCompletedAppraisals() : null,
                    appraiser != null ? specialtiesByProfileId.getOrDefault(appraiser.getId(), List.of()) : List.of(),
                    product != null ? product.getTitle() : null,
                    thumbnailUrl,
                    req != null ? req.getExpectedPrice() : null,
                    req != null ? req.getDeadline() : null,
                    latestReport != null ? latestReport.getStatus().name() : null,
                    latestReport != null ? latestReport.getAssessedValue() : null,
                    assignment.getRejectionCount()
            ));
        }
        return result;
    }

    private String resolveListingThumbnail(Product product, Map<UUID, MediaViewResponse> mediaByFileId) {
        if (product == null) {
            return null;
        }
        List<UUID> fileIds = product.getImageFileIds();
        if (fileIds != null && !fileIds.isEmpty()) {
            MediaViewResponse view = mediaByFileId.get(fileIds.get(0));
            if (view != null && view.viewUrl() != null && !view.viewUrl().isBlank()) {
                return view.viewUrl();
            }
        }
        List<String> legacyImages = product.getImages();
        if (legacyImages != null) {
            for (String url : legacyImages) {
                if (url != null && !url.isBlank()) {
                    return url;
                }
            }
        }
        return null;
    }

    private String resolveAvatar(Appraiser appraiser, User user) {
        if (appraiser != null && appraiser.getAvatarUrl() != null && !appraiser.getAvatarUrl().isBlank()) {
            return appraiser.getAvatarUrl();
        }
        if (user != null) {
            if (user.getAvatarFileId() != null) {
                try {
                    return fileStorageService.generateAvatarViewUrl(user.getAvatarFileId());
                } catch (RuntimeException ignored) {
                    // Fallback to legacy avatarUrl when avatar file is unavailable.
                }
            }
            if (user.getAvatarUrl() != null && !user.getAvatarUrl().isBlank()) {
                return user.getAvatarUrl();
            }
        }
        return null;
    }
}
