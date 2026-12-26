package com.moldy.moldymarket.wallet.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.storage.dto.response.MediaViewResponse;
import com.moldy.moldymarket.common.storage.enums.FilePurpose;
import com.moldy.moldymarket.common.storage.service.FileStorageService;
import com.moldy.moldymarket.config.CurrentUser;
import com.moldy.moldymarket.order.entity.OrderFunds;
import com.moldy.moldymarket.order.repository.OrderFundsRepository;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.user.repository.UserRepository;
import com.moldy.moldymarket.wallet.dto.request.SubmitEvidenceRequest;
import com.moldy.moldymarket.wallet.dto.response.TransferEvidenceResponse;
import com.moldy.moldymarket.wallet.entity.TransferEvidence;
import com.moldy.moldymarket.wallet.entity.WalletTransaction;
import com.moldy.moldymarket.wallet.enums.EvidenceKind;
import com.moldy.moldymarket.wallet.repository.TransferEvidenceRepository;
import com.moldy.moldymarket.wallet.repository.WalletTransactionRepository;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class TransferEvidenceService {
    public static final String REF_SELLER_PAYOUT = "ORDER_PAYOUT";
    public static final String REF_DISPUTE_REFUND = "DISPUTE_REFUND";
    public static final String REF_WITHDRAWAL = "WITHDRAWAL";

    static final Map<String, EvidenceKind> LATER_KINDS = Map.of(
            REF_SELLER_PAYOUT, EvidenceKind.SELLER_SETTLEMENT,
            REF_DISPUTE_REFUND, EvidenceKind.BUYER_REFUND);

    TransferEvidenceRepository evidenceRepository;
    OrderFundsRepository orderFundsRepository;
    WalletTransactionRepository walletTransactionRepository;
    FileStorageService fileStorageService;
    UserRepository userRepository;
    CurrentUser currentUser;

    @Transactional
    public TransferEvidence attach(EvidenceKind kind, String refType, String refId,
                                   List<UUID> fileIds, String note, UUID adminId) {
        List<UUID> ids = normalize(fileIds);
        if(evidenceRepository.existsByReferenceTypeAndReferenceId(refType, refId)){
            throw new AppException(ErrorCode.EVIDENCE_ALREADY_SUBMITTED);
        }
        fileStorageService.validateAndLinkFiles(ids, adminId, FilePurpose.TRANSFER_EVIDENCE);
        return record(kind, refType, refId, ids, note, adminId);
    }

    @Transactional
    public TransferEvidence record(EvidenceKind kind, String refType, String refId,
                                   List<UUID> fileIds, String note, UUID adminId) {
        List<UUID> ids = normalize(fileIds);

        if (kind == null || refType == null || refType.isBlank()
                || refId == null || refId.isBlank() || adminId == null) {
            throw new AppException(ErrorCode.INVALID_REQUEST);
        }

        if(evidenceRepository.existsByReferenceTypeAndReferenceId(refType, refId)){
            throw new AppException(ErrorCode.EVIDENCE_ALREADY_SUBMITTED);
        }

        TransferEvidence e = new TransferEvidence();
        e.setKind(kind);
        e.setReferenceType(refType);
        e.setReferenceId(refId);
        String trimmedNote = note == null ? null : note.trim();
        e.setNote(trimmedNote == null || trimmedNote.isEmpty() ? null : trimmedNote);
        e.setSubmittedBy(adminId);
        e.setFileIds(new ArrayList<>(ids));
        try {
            return evidenceRepository.saveAndFlush(e);
        } catch (DataIntegrityViolationException ex) {
            throw new AppException(ErrorCode.EVIDENCE_ALREADY_SUBMITTED);
        }
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public TransferEvidenceResponse submitLater(SubmitEvidenceRequest request){
        EvidenceKind kind = LATER_KINDS.get(request.referenceType());
        if (kind == null) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "referenceType must be ORDER_PAYOUT or DISPUTE_REFUND");
        }
        if (!walletTransactionRepository.existsByReferenceTypeAndReferenceId(
                request.referenceType(), request.referenceId())) {
            throw new AppException(ErrorCode.EVIDENCE_TRANSACTION_NOT_FOUND);
        }
        if (REF_SELLER_PAYOUT.equals(request.referenceType())) {
            // An invalid-bank payout is a wallet credit, never a bank transfer.
            UUID orderId;
            try {
                orderId = UUID.fromString(request.referenceId());
            } catch (IllegalArgumentException ex) {
                throw new AppException(ErrorCode.INVALID_REQUEST);
            }
            if (orderFundsRepository.findById(orderId)
                    .filter(f -> f.getState() == OrderFunds.State.BANK_ACCOUNT_INVALID).isPresent()) {
                throw new AppException(ErrorCode.INVALID_ESCROW_STATE);
            }
        }
        UUID adminId = currentUser.findCurrentUser().getId();
        TransferEvidence saved = attach(kind, request.referenceType(), request.referenceId(),
                request.fileIds(), request.note(), adminId);
        return toResponse(saved, loadNames(List.of(saved)));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(readOnly = true)
    public Optional<TransferEvidenceResponse> findForAdmin(String refType, String refId) {
        return evidenceRepository.findByReferenceTypeAndReferenceId(refType, refId)
                .map(e -> toResponse(e, loadNames(List.of(e))));
    }

    //evidences in transaction history (hidden admin identity)
    @Transactional(readOnly = true)
    public Map<String, TransferEvidenceResponse> findForTransactions(Collection<WalletTransaction> txs) {
        Set<String> refIds = txs.stream().map(WalletTransaction::getReferenceId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        if (refIds.isEmpty()) return Map.of();
        Set<String> wanted = txs.stream().filter(t -> t.getReferenceId() != null)
                .map(t -> key(t.getReferenceType(), t.getReferenceId())).collect(Collectors.toSet());
        Map<String, TransferEvidenceResponse> result = new HashMap<>();
        for (TransferEvidence e : evidenceRepository.findAllByReferenceIdIn(refIds)) {
            String k = key(e.getReferenceType(), e.getReferenceId());
            if (wanted.contains(k)) result.put(k, toResponse(e, Map.of()).forUser());
        }
        return result;
    }
    public static String key(String type, String id) {
        return type + "|" + id;
    }

    //helpers
    private Map<UUID, String> loadNames(Collection<TransferEvidence> list) {
        Set<UUID> ids = list.stream().map(TransferEvidence::getSubmittedBy).collect(Collectors.toSet());
        return userRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(User::getId, u -> u.getFullName() != null ? u.getFullName() : u.getEmail()));
    }

    private TransferEvidenceResponse toResponse(TransferEvidence e, Map<UUID, String> names) {
        List<MediaViewResponse> media = e.getFileIds().isEmpty() ? List.of()
                : fileStorageService.getMediaViews(e.getFileIds());
        return new TransferEvidenceResponse(e.getId(), e.getKind(), e.getReferenceType(), e.getReferenceId(),
                e.getNote(), e.getSubmittedBy(), names.get(e.getSubmittedBy()), e.getSubmittedAt(), media);
    }
    private List<UUID> normalize(List<UUID> fileIds){
        if(fileIds == null || fileIds.isEmpty()){
            throw new AppException(ErrorCode.INVALID_REQUEST, "Must attach transfer evidence");
        }
        List<UUID> ids = fileIds.stream().filter(Objects::nonNull).distinct().toList();
        if(ids.isEmpty() || ids.size() > 5){
            throw new AppException(ErrorCode.INVALID_REQUEST, "Evidence files must be from 1 to 5");
        }
        return ids;
    }

}
