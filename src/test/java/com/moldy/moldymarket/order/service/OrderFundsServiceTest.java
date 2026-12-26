package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.store.entity.Store;
import com.moldy.moldymarket.store.repository.StoreRepository;
import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.storage.enums.FilePurpose;
import com.moldy.moldymarket.common.storage.service.FileStorageService;
import com.moldy.moldymarket.order.entity.CheckoutGroup;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.entity.OrderFunds;
import com.moldy.moldymarket.order.enums.CancelReasonCode;
import com.moldy.moldymarket.order.enums.CancelledBy;
import com.moldy.moldymarket.order.enums.CheckoutGroupStatus;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.event.SellerSettlementCompletedEvent;
import com.moldy.moldymarket.order.repository.OrderFundsRepository;
import com.moldy.moldymarket.order.repository.OrderRepository;
import com.moldy.moldymarket.payment.entity.Payment;
import com.moldy.moldymarket.payment.enums.PaymentMethod;
import com.moldy.moldymarket.payment.enums.PaymentStatus;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.user.entity.UserStatus;
import com.moldy.moldymarket.user.repository.UserRepository;
import com.moldy.moldymarket.wallet.enums.EvidenceKind;
import com.moldy.moldymarket.wallet.repository.EscrowHoldRepository;
import com.moldy.moldymarket.wallet.service.TransferEvidenceService;
import com.moldy.moldymarket.wallet.service.WalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OrderFundsServiceTest {

    @Mock StoreRepository storeRepository;
    @Mock OrderRepository orderRepository;
    @Mock OrderFundsRepository fundsRepository;
    @Mock EscrowHoldRepository escrowHoldRepository;
    @Mock WalletService walletService;
    @Mock UserRepository userRepository;
    @Mock FileStorageService fileStorageService;
    @Mock TransferEvidenceService transferEvidenceService;
    @Mock
    ApplicationEventPublisher eventPublisher;


    @InjectMocks OrderFundsService service;

    private final Instant now = Instant.parse("2026-12-01T10:00:00Z");
    private UUID orderId;
    private UUID sellerId;
    private UUID adminId;
    private UUID evidenceId;
    private Order order;
    private OrderFunds funds;
    private User seller;

    @BeforeEach
    void setUp() {
        orderId = UUID.randomUUID();
        sellerId = UUID.randomUUID();
        adminId = UUID.randomUUID();
        evidenceId = UUID.randomUUID();

        order = Order.builder()
                .buyerId(UUID.randomUUID())
                .sellerId(sellerId)
                .orderCode("ORDTEST01")
                .status(OrderStatus.COMPLETED)
                .receiverName("Buyer")
                .receiverPhone("0900000000")
                .shippingAddress("Test address")
                .shippingFee(BigDecimal.ZERO)
                .totalAmount(new BigDecimal("500000.00"))
                .build();
        ReflectionTestUtils.setField(order, "id", orderId);
        order.setReturnDeadline(now.minusSeconds(1));

        funds = new OrderFunds(orderId, new BigDecimal("500000.00"), now.minusSeconds(100));
        seller = new User();
        seller.setId(sellerId);
        seller.setFullName("Settlement Seller");
    }

    @Test
    void zeroPayoutSettlesOnceWithoutBankOrWalletTransfer() {
        var zero = new OrderFunds(orderId, BigDecimal.ZERO, now.minusSeconds(100));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(fundsRepository.findByOrderIdForUpdate(orderId)).thenReturn(Optional.of(zero));
        service.releaseIfDue(orderId, now);
        service.releaseIfDue(orderId, now);
        assertThat(zero.getState()).isEqualTo(OrderFunds.State.CAPTURED);
        verify(fundsRepository).save(zero);
        verifyNoInteractions(userRepository, walletService, transferEvidenceService);
    }

    @Test
    @DisplayName("Does not release when order is not completed")
    void releaseIfDue_doesNothing_whenOrderNotCompleted() {
        order.setStatus(OrderStatus.DELIVERED);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));

        service.releaseIfDue(orderId, now);

        verifyNoInteractions(fundsRepository, userRepository, walletService);
    }

    @Test
    @DisplayName("Does not release before return deadline")
    void releaseIfDue_doesNothing_whenDeadlineIsInFuture() {
        order.setReturnDeadline(now.plusSeconds(60));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));

        service.releaseIfDue(orderId, now);

        verifyNoInteractions(fundsRepository, userRepository, walletService);
    }

    @Test
    @DisplayName("Does nothing when funds record is missing")
    void releaseIfDue_doesNothing_whenFundsMissing() {
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(fundsRepository.findByOrderIdForUpdate(orderId)).thenReturn(Optional.empty());

        service.releaseIfDue(orderId, now);

        verifyNoInteractions(userRepository, walletService);
    }

    @Test
    @DisplayName("Credits wallet when seller has no linked bank account")
    void releaseIfDue_creditsWallet_whenSellerHasNoBankAccount() {
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(fundsRepository.findByOrderIdForUpdate(orderId)).thenReturn(Optional.of(funds));
        when(userRepository.findById(sellerId)).thenReturn(Optional.of(seller));

        service.releaseIfDue(orderId, now);

        assertThat(funds.getState()).isEqualTo(OrderFunds.State.CAPTURED);
        assertThat(funds.getSettledAt()).isNotNull();
        verify(walletService).creditSellerPayout(
                sellerId, orderId, "ORDTEST01", new BigDecimal("500000.00"));
        verify(fundsRepository).save(funds);
    }

    @Test
    void missingStoreRequiresReconciliationInsteadOfPayingTheListingAuthor() {
        var storeId = UUID.randomUUID();
        order.setStoreId(storeId);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(fundsRepository.findByOrderIdForUpdate(orderId)).thenReturn(Optional.of(funds));
        when(storeRepository.findById(storeId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.releaseIfDue(orderId, now))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED);
        assertThat(funds.getState()).isEqualTo(OrderFunds.State.HELD);
        verifyNoInteractions(userRepository, walletService);
    }

    @Test
    void releaseIfDue_usesOwnerBankAccountForLegacyStaffOrder() {
        UUID storeId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        order.setStoreId(storeId);
        User owner = new User();
        owner.setId(ownerId);
        owner.setFullName("Store Owner");
        owner.setBankName("Test Bank");
        owner.setBankAccountNumber("0123456789");
        when(storeRepository.findById(storeId)).thenReturn(Optional.of(new Store(ownerId, "Shop", "", "Address")));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(fundsRepository.findByOrderIdForUpdate(orderId)).thenReturn(Optional.of(funds));
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(owner));

        service.releaseIfDue(orderId, now);

        assertThat(funds.getState()).isEqualTo(OrderFunds.State.PENDING_BANK_TRANSFER);
        assertThat(funds.getSettlementBankAccountHolder()).isEqualTo("Store Owner");
        verifyNoInteractions(walletService);
    }

    @Test
    @DisplayName("Queues bank transfer and snapshots seller bank details")
    void releaseIfDue_queuesBankTransfer_whenSellerHasBankAccount() {
        seller.setBankName("Vietcombank");
        seller.setBankAccountNumber("0123456789");
        seller.setFullName("Settlement Seller");

        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(fundsRepository.findByOrderIdForUpdate(orderId)).thenReturn(Optional.of(funds));
        when(userRepository.findById(sellerId)).thenReturn(Optional.of(seller));

        service.releaseIfDue(orderId, now);

        assertThat(funds.getState()).isEqualTo(OrderFunds.State.PENDING_BANK_TRANSFER);
        assertThat(funds.getSettlementBankName()).isEqualTo("Vietcombank");
        assertThat(funds.getSettlementBankAccountNumber()).isEqualTo("0123456789");
        assertThat(funds.getSettlementBankAccountHolder()).isEqualTo("Settlement Seller");
        assertThat(funds.getSettlementRequestedAt()).isNotNull();
        assertThat(funds.getSettledAt()).isNull();

        verify(fundsRepository).save(funds);
        verify(walletService, never()).creditSellerPayout(any(), any(), anyString(), any());
    }

    @Test
    @DisplayName("Does not process funds that are no longer HELD")
    void releaseIfDue_doesNothing_whenFundsAlreadyCaptured() {
        funds.capture(now);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(fundsRepository.findByOrderIdForUpdate(orderId)).thenReturn(Optional.of(funds));

        service.releaseIfDue(orderId, now);

        verifyNoInteractions(userRepository, walletService);
        verify(fundsRepository, never()).save(any());
    }

    @Test
    @DisplayName("Completes pending bank transfer with multiple evidence files")
    void completeBankTransfer_completes_whenEvidenceIsValid() {
        List<UUID> evidenceFileIds = List.of(
                evidenceId,
                UUID.randomUUID()
        );
        String note = "Bank transfer reference: FT123456";

        funds.requestBankTransfer(
                "Vietcombank",
                "0123456789",
                "Settlement Seller",
                now.minusSeconds(10)
        );
        funds.claimTransfer(adminId);

        when(orderRepository.findByIdForUpdate(orderId))
                .thenReturn(Optional.of(order));
        when(fundsRepository.findByOrderIdForUpdate(orderId))
                .thenReturn(Optional.of(funds));

        service.completeBankTransfer(orderId, evidenceFileIds, note, adminId);

        assertThat(funds.getState())
                .isEqualTo(OrderFunds.State.BANK_TRANSFER_COMPLETED);
        assertThat(funds.getTransferEvidenceFileId())
                .isEqualTo(evidenceId);
        assertThat(funds.getSettledAt()).isNotNull();

        verify(fileStorageService).validateAndLinkFiles(
                evidenceFileIds,
                adminId,
                FilePurpose.TRANSFER_EVIDENCE
        );

        verify(fundsRepository).save(funds);

        verify(transferEvidenceService).record(
                EvidenceKind.SELLER_SETTLEMENT,
                TransferEvidenceService.REF_SELLER_PAYOUT,
                orderId.toString(),
                evidenceFileIds,
                note,
                adminId
        );

        verify(eventPublisher).publishEvent(
                any(SellerSettlementCompletedEvent.class)
        );

        // A bank transfer must not credit the seller's wallet.
        verify(walletService, never())
                .creditSellerPayout(any(), any(), anyString(), any());
    }

    @Test
    @DisplayName("Rejects completion when evidence list is null")
    void completeBankTransfer_rejectsNullEvidenceList() {
        assertThatThrownBy(() ->
                service.completeBankTransfer(orderId, null, "Transfer note", adminId)
        )
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.INVALID_REQUEST
                );

        verifyNoInteractions(
                orderRepository,
                fundsRepository,
                fileStorageService,
                transferEvidenceService,
                eventPublisher,
                walletService
        );
    }

    @Test
    @DisplayName("Rejects completion when evidence list is empty")
    void completeBankTransfer_rejectsEmptyEvidenceList() {
        assertThatThrownBy(() ->
                service.completeBankTransfer(orderId, List.of(), "Transfer note", adminId)
        )
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.INVALID_REQUEST
                );

        verifyNoInteractions(
                orderRepository,
                fundsRepository,
                fileStorageService,
                transferEvidenceService,
                eventPublisher,
                walletService
        );
    }

    @Test
    @DisplayName("Rejects completion when evidence list contains more than five files")
    void completeBankTransfer_rejectsMoreThanFiveEvidenceFiles() {
        List<UUID> evidenceFileIds = List.of(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID()
        );

        assertThatThrownBy(() ->
                service.completeBankTransfer(
                        orderId,
                        evidenceFileIds,
                        "Transfer note",
                        adminId
                )
        )
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.INVALID_REQUEST
                );

        verifyNoInteractions(
                orderRepository,
                fundsRepository,
                fileStorageService,
                transferEvidenceService,
                eventPublisher,
                walletService
        );
    }

    @Test
    @DisplayName("Rejects completion when admin ID is null")
    void completeBankTransfer_rejectsNullAdmin() {
        assertThatThrownBy(() -> service.completeBankTransfer(orderId, List.of(evidenceId), "Transfer note", null))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_REQUEST);

        verifyNoInteractions(orderRepository, fundsRepository, fileStorageService, walletService);
    }


    @Test
    @DisplayName("Rejects completion when funds are not pending bank transfer")
    void completeBankTransfer_rejectsWrongState() {
        when(orderRepository.findByIdForUpdate(orderId))
                .thenReturn(Optional.of(order));
        when(fundsRepository.findByOrderIdForUpdate(orderId))
                .thenReturn(Optional.of(funds));

        assertThatThrownBy(() ->
                service.completeBankTransfer(
                        orderId,
                        List.of(evidenceId),
                        "Transfer note",
                        adminId
                )
        )
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.INVALID_ESCROW_STATE
                );

        verifyNoInteractions(
                fileStorageService,
                transferEvidenceService,
                eventPublisher,
                walletService
        );
        verify(fundsRepository, never()).save(any());
    }

    @Test
    @DisplayName("Rejects completion when funds record is missing")
    void completeBankTransfer_rejectsMissingFunds() {
        when(orderRepository.findByIdForUpdate(orderId))
                .thenReturn(Optional.of(order));
        when(fundsRepository.findByOrderIdForUpdate(orderId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() ->
                service.completeBankTransfer(
                        orderId,
                        List.of(evidenceId),
                        "Transfer note",
                        adminId
                )
        )
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED
                );

        verifyNoInteractions(
                fileStorageService,
                transferEvidenceService,
                eventPublisher,
                walletService
        );
    }

    @Test
    void invalidAccountRequiresClaimantReasonAndExplicitNoTransferConfirmation() {
        var storeId = UUID.randomUUID();
        order.setStoreId(storeId);
        funds.requestBankTransfer("Test bank", "0123456789", "Seller", now);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(fundsRepository.findByOrderIdForUpdate(orderId)).thenReturn(Optional.of(funds));
        when(storeRepository.findByIdForUpdate(storeId)).thenReturn(
                Optional.of(new Store(UUID.randomUUID(), "Shop", "", "Address")));
        assertThatThrownBy(() -> service.settleInvalidAccount(orderId, adminId, "Name mismatch", true))
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN);
        funds.claimTransfer(adminId);
        assertThatThrownBy(() -> service.settleInvalidAccount(orderId, UUID.randomUUID(), "Name mismatch", true))
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN);
        assertThatThrownBy(() -> service.settleInvalidAccount(orderId, adminId, "Name mismatch", false))
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_REQUEST);
        assertThatThrownBy(() -> service.settleInvalidAccount(orderId, adminId, "    ", true))
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_REQUEST);
        assertThat(funds.isPendingBankTransfer()).isTrue();
        verifyNoInteractions(walletService, eventPublisher, fileStorageService);
    }

    @Test
    void invalidAccountDoesNotRedirectPersonalSalesOrMissingStores() {
        funds.requestBankTransfer("Test bank", "0123456789", "Seller", now);
        funds.claimTransfer(adminId);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(fundsRepository.findByOrderIdForUpdate(orderId)).thenReturn(Optional.of(funds));
        assertThatThrownBy(() -> service.settleInvalidAccount(orderId, adminId, "Name mismatch", true))
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_ORDER_STATE);
        order.setStoreId(UUID.randomUUID());
        assertThatThrownBy(() -> service.settleInvalidAccount(orderId, adminId, "Name mismatch", true))
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED);
        verifyNoInteractions(walletService, eventPublisher);
    }

    @Test
    void onlyClaimantCanReadBankInstructionsOrCompleteSettlement() {
        funds.requestBankTransfer("Test bank", "0123456789", "Seller", now);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(fundsRepository.findByOrderIdForUpdate(orderId)).thenReturn(Optional.of(funds));
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(fundsRepository.findById(orderId)).thenReturn(Optional.of(funds));
        assertThat(service.getSettlement(orderId, adminId).settlement().bankAccountNumber()).isEqualTo("****6789");
        assertThatThrownBy(() -> service.completeBankTransfer(orderId, List.of(evidenceId), null, adminId))
                .isInstanceOf(AppException.class);
        service.claimSettlement(orderId, adminId);
        var first = funds.getTransferClaim();
        service.claimSettlement(orderId, adminId);
        assertThat(funds.getTransferClaim()).isSameAs(first);
        var other = UUID.randomUUID();
        assertThatThrownBy(() -> service.claimSettlement(orderId, other)).isInstanceOf(AppException.class);
        assertThat(service.getSettlement(orderId, adminId).settlement().bankAccountNumber()).isEqualTo("0123456789");
        assertThat(service.getSettlement(orderId, other).settlement().bankAccountNumber()).isEqualTo("****6789");
        assertThatThrownBy(() -> service.completeBankTransfer(orderId, List.of(evidenceId), null, other))
                .isInstanceOf(AppException.class);
        verifyNoInteractions(fileStorageService, walletService);
    }

    @Test
    @DisplayName("Does not complete settlement when evidence validation fails")
    void completeBankTransfer_doesNotComplete_whenEvidenceValidationFails() {
        funds.requestBankTransfer(
                "Vietcombank",
                "0123456789",
                "Settlement Seller",
                now.minusSeconds(10)
        );
        funds.claimTransfer(adminId);

        List<UUID> evidenceFileIds = List.of(evidenceId);

        when(orderRepository.findByIdForUpdate(orderId))
                .thenReturn(Optional.of(order));
        when(fundsRepository.findByOrderIdForUpdate(orderId))
                .thenReturn(Optional.of(funds));

        doThrow(new AppException(ErrorCode.INVALID_REQUEST))
                .when(fileStorageService)
                .validateAndLinkFiles(
                        evidenceFileIds,
                        adminId,
                        FilePurpose.TRANSFER_EVIDENCE
                );

        assertThatThrownBy(() ->
                service.completeBankTransfer(
                        orderId,
                        evidenceFileIds,
                        "Transfer note",
                        adminId
                )
        ).isInstanceOf(AppException.class);

        assertThat(funds.getState())
                .isEqualTo(OrderFunds.State.PENDING_BANK_TRANSFER);
        assertThat(funds.getTransferEvidenceFileId()).isNull();
        assertThat(funds.getSettledAt()).isNull();

        verify(fundsRepository, never()).save(any());
        verifyNoInteractions(
                transferEvidenceService,
                eventPublisher,
                walletService
        );
    }

    @Test
    @DisplayName("Should refund held funds when seller cancels a paid online order")
    void refundSellerCancelledOrder_success() {
        Payment payment = prepareSellerCancelledOnlineOrder();

        when(orderRepository.findByIdForUpdate(orderId))
                .thenReturn(Optional.of(order));

        when(fundsRepository.findByOrderIdForUpdate(orderId))
                .thenReturn(Optional.of(funds));

        service.refundSellerCancelledOrder(orderId, payment);

        assertThat(funds.getState())
                .isEqualTo(OrderFunds.State.REFUNDED);

        assertThat(funds.getSettledAt()).isNotNull();

        assertThat(order.getStatus())
                .isEqualTo(OrderStatus.CANCELLED);

        assertThat(order.getCancelledBy())
                .isEqualTo(CancelledBy.SELLER);

        assertThat(payment.getStatus())
                .isEqualTo(PaymentStatus.SUCCESSFUL);

        verify(walletService).creditSellerCancellationRefund(
                order.getBuyerId(),
                orderId,
                order.getOrderCode(),
                new BigDecimal("500000.00")
        );

        verifyNoInteractions(
                transferEvidenceService,
                fileStorageService
        );
    }

    @Test
    @DisplayName("Should not refund the same cancelled order twice")
    void refundSellerCancelledOrder_isIdempotent() {
        Payment payment = prepareSellerCancelledOnlineOrder();

        when(orderRepository.findByIdForUpdate(orderId))
                .thenReturn(Optional.of(order));

        when(fundsRepository.findByOrderIdForUpdate(orderId))
                .thenReturn(Optional.of(funds));

        service.refundSellerCancelledOrder(orderId, payment);

        Instant firstRefundTime = funds.getSettledAt();

        service.refundSellerCancelledOrder(orderId, payment);

        assertThat(funds.getState())
                .isEqualTo(OrderFunds.State.REFUNDED);

        assertThat(funds.getSettledAt())
                .isEqualTo(firstRefundTime);

        verify(walletService, times(1))
                .creditSellerCancellationRefund(
                        order.getBuyerId(),
                        orderId,
                        order.getOrderCode(),
                        new BigDecimal("500000.00")
                );
    }

    @Test
    @DisplayName("Should reject wallet refund for a COD cancellation")
    void refundSellerCancelledOrder_rejectsCod() {
        Payment payment = prepareSellerCancelledOnlineOrder();

        payment.setMethod(PaymentMethod.COD);

        when(orderRepository.findByIdForUpdate(orderId))
                .thenReturn(Optional.of(order));

        assertThatThrownBy(() ->
                service.refundSellerCancelledOrder(orderId, payment)
        )
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.INVALID_ORDER_STATE
                );

        assertThat(funds.getState())
                .isEqualTo(OrderFunds.State.HELD);

        verifyNoInteractions(
                walletService,
                fundsRepository
        );
    }

    @Test
    @DisplayName("Should reject refund when online payment is pending")
    void refundSellerCancelledOrder_rejectsPendingPayment() {
        prepareSellerCancelledOnlineOrder();

        Payment pendingPayment = Payment.builder()
                .checkoutGroupId(order.getCheckoutGroup().getId())
                .payerId(order.getBuyerId())
                .amount(order.getTotalAmount())
                .method(PaymentMethod.ONLINE_BANKING)
                .expiredAt(now.plusSeconds(600))
                .build();

        when(orderRepository.findByIdForUpdate(orderId))
                .thenReturn(Optional.of(order));

        assertThatThrownBy(() ->
                service.refundSellerCancelledOrder(
                        orderId,
                        pendingPayment
                )
        )
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.INVALID_ORDER_STATE
                );

        verifyNoInteractions(
                walletService,
                fundsRepository
        );
    }

    @Test
    @DisplayName("Should require reconciliation when order funds are missing")
    void refundSellerCancelledOrder_rejectsMissingFunds() {
        Payment payment = prepareSellerCancelledOnlineOrder();

        when(orderRepository.findByIdForUpdate(orderId))
                .thenReturn(Optional.of(order));

        when(fundsRepository.findByOrderIdForUpdate(orderId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() ->
                service.refundSellerCancelledOrder(orderId, payment)
        )
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED
                );

        verifyNoInteractions(walletService);
    }


    @Test
    @DisplayName("Should reject refund when seller already received the payout")
    void refundSellerCancelledOrder_rejectsCapturedFunds() {
        Payment payment = prepareSellerCancelledOnlineOrder();

        funds.capture(now);

        when(orderRepository.findByIdForUpdate(orderId))
                .thenReturn(Optional.of(order));

        when(fundsRepository.findByOrderIdForUpdate(orderId))
                .thenReturn(Optional.of(funds));

        assertThatThrownBy(() ->
                service.refundSellerCancelledOrder(orderId, payment)
        )
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.INVALID_ESCROW_STATE
                );

        assertThat(funds.getState())
                .isEqualTo(OrderFunds.State.CAPTURED);

        verifyNoInteractions(walletService);
    }

    @Test
    @DisplayName("Should reject refund when funds are awaiting bank transfer")
    void refundSellerCancelledOrder_rejectsPendingBankTransfer() {
        Payment payment = prepareSellerCancelledOnlineOrder();

        funds.requestBankTransfer(
                "MB Bank",
                "0123456789",
                "TEST SELLER",
                now
        );

        when(orderRepository.findByIdForUpdate(orderId))
                .thenReturn(Optional.of(order));

        when(fundsRepository.findByOrderIdForUpdate(orderId))
                .thenReturn(Optional.of(funds));

        assertThatThrownBy(() ->
                service.refundSellerCancelledOrder(orderId, payment)
        )
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.INVALID_ESCROW_STATE
                );

        assertThat(funds.getState())
                .isEqualTo(OrderFunds.State.PENDING_BANK_TRANSFER);

        verifyNoInteractions(walletService);
    }

    @Test
    @DisplayName("Refunded seller-cancelled order must never be settled")
    void refundSellerCancelledOrder_preventsFutureSettlement() {
        Payment payment = prepareSellerCancelledOnlineOrder();

        when(orderRepository.findByIdForUpdate(orderId))
                .thenReturn(Optional.of(order));

        when(fundsRepository.findByOrderIdForUpdate(orderId))
                .thenReturn(Optional.of(funds));

        service.refundSellerCancelledOrder(orderId, payment);

        // Simulate the settlement scheduler running later.
        service.releaseIfDue(
                orderId,
                now.plusSeconds(864000)
        );

        assertThat(funds.getState())
                .isEqualTo(OrderFunds.State.REFUNDED);

        assertThat(order.getStatus())
                .isEqualTo(OrderStatus.CANCELLED);

        verify(walletService, times(1))
                .creditSellerCancellationRefund(
                        order.getBuyerId(),
                        orderId,
                        order.getOrderCode(),
                        new BigDecimal("500000.00")
                );

        verify(walletService, never())
                .creditSellerPayout(
                        any(),
                        any(),
                        any(),
                        any()
                );

        verifyNoInteractions(
                userRepository,
                transferEvidenceService,
                fileStorageService
        );
    }

    @Test
    @DisplayName("Should reject refund when recorded funds differ from order total")
    void refundSellerCancelledOrder_rejectsInconsistentAmount() {
        Payment payment = prepareSellerCancelledOnlineOrder();

        OrderFunds inconsistentFunds = new OrderFunds(
                orderId,
                new BigDecimal("900000.00"),
                now.minusSeconds(60)
        );

        when(orderRepository.findByIdForUpdate(orderId))
                .thenReturn(Optional.of(order));

        when(fundsRepository.findByOrderIdForUpdate(orderId))
                .thenReturn(Optional.of(inconsistentFunds));

        assertThatThrownBy(() ->
                service.refundSellerCancelledOrder(orderId, payment)
        )
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue(
                        "errorCode",
                        ErrorCode.ORDER_FUNDS_RECONCILIATION_REQUIRED
                );

        assertThat(inconsistentFunds.getState())
                .isEqualTo(OrderFunds.State.HELD);

        verifyNoInteractions(walletService);
    }

    @Test
    @DisplayName("Should refund only the cancelled order amount in a multi-seller checkout")
    void refundSellerCancelledOrder_refundsOnlyIndividualOrderAmount() {
        Payment payment = prepareSellerCancelledOnlineOrder();

        // The entire checkout costs 1,500,000 VND.
        payment.setAmount(new BigDecimal("1500000.00"));

        order.getCheckoutGroup()
                .setTotalAmount(new BigDecimal("1500000.00"));

        when(orderRepository.findByIdForUpdate(orderId))
                .thenReturn(Optional.of(order));

        when(fundsRepository.findByOrderIdForUpdate(orderId))
                .thenReturn(Optional.of(funds));

        service.refundSellerCancelledOrder(orderId, payment);

        // This individual order only costs 500,000 VND.
        verify(walletService).creditSellerCancellationRefund(
                order.getBuyerId(),
                orderId,
                order.getOrderCode(),
                new BigDecimal("500000.00")
        );

        assertThat(payment.getAmount())
                .isEqualByComparingTo("1500000.00");

        assertThat(payment.getStatus())
                .isEqualTo(PaymentStatus.SUCCESSFUL);

        assertThat(order.getCheckoutGroup().getStatus())
                .isEqualTo(CheckoutGroupStatus.PAID);

        assertThat(funds.getState())
                .isEqualTo(OrderFunds.State.REFUNDED);
    }

    @Test
    @DisplayName("Should propagate wallet failures to allow transaction rollback")
    void refundSellerCancelledOrder_propagatesWalletFailure() {
        Payment payment = prepareSellerCancelledOnlineOrder();

        when(orderRepository.findByIdForUpdate(orderId))
                .thenReturn(Optional.of(order));

        when(fundsRepository.findByOrderIdForUpdate(orderId))
                .thenReturn(Optional.of(funds));

        doThrow(new IllegalStateException("Wallet credit failed"))
                .when(walletService)
                .creditSellerCancellationRefund(
                        order.getBuyerId(),
                        orderId,
                        order.getOrderCode(),
                        new BigDecimal("500000.00")
                );

        assertThatThrownBy(() ->
                service.refundSellerCancelledOrder(orderId, payment)
        )
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Wallet credit failed");
    }

    //helpers
    private Payment prepareSellerCancelledOnlineOrder() {
        Payment payment = preparePaidOnlineOrder();
        order.cancelBySeller(CancelReasonCode.PRODUCT_DAMAGED, "Product was damaged during packaging.", now);
        return payment;
    }

    private Payment preparePaidOnlineOrder() {
        UUID checkoutId = UUID.randomUUID();

        CheckoutGroup checkout = CheckoutGroup.builder()
                .buyerId(order.getBuyerId())
                .totalAmount(order.getTotalAmount())
                .expiredAt(now.plusSeconds(600))
                .build();

        ReflectionTestUtils.setField(
                checkout,
                "id",
                checkoutId
        );

        checkout.setStatus(CheckoutGroupStatus.PAID);
        checkout.addOrder(order);

        order.setStatus(OrderStatus.PENDING_CONFIRMED);
        order.setReturnDeadline(null);
        order.setPaidAt(now.minusSeconds(60));

        Payment payment = Payment.builder()
                .checkoutGroupId(checkoutId)
                .payerId(order.getBuyerId())
                .amount(order.getTotalAmount())
                .method(PaymentMethod.ONLINE_BANKING)
                .expiredAt(now.plusSeconds(600))
                .build();

        payment.setStatus(PaymentStatus.SUCCESSFUL);
        payment.setPaidAt(now.minusSeconds(60));

        return payment;
    }

    @Test
    void paidPendingRefundChecksPermanentStoreOwnerLockAndCreditsOnce() {
        Payment payment = preparePaidOnlineOrder();
        UUID owner = UUID.randomUUID();
        UUID storeId = UUID.randomUUID();
        order.setStoreId(storeId);
        when(storeRepository.findById(storeId)).thenReturn(Optional.of(
                new Store(owner, "Shop", "description", "Address")));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        User storeOwner = new User();
        storeOwner.setId(owner);
        storeOwner.setStatus(UserStatus.ACTIVE);
        when(userRepository.findByIdForUpdate(owner)).thenReturn(Optional.of(storeOwner));

        assertThatThrownBy(() -> service.refundPendingOrderOfLockedSeller(orderId, payment))
                .isInstanceOf(AppException.class);
        storeOwner.lock(adminId, "Temporary lock", now, now.plusSeconds(3600));
        assertThatThrownBy(() -> service.refundPendingOrderOfLockedSeller(orderId, payment))
                .isInstanceOf(AppException.class);
        verifyNoInteractions(fundsRepository, walletService);

        storeOwner.setStatus(UserStatus.ACTIVE);
        storeOwner.lock(adminId, "Permanent lock", now);
        when(fundsRepository.findByOrderIdForUpdate(orderId)).thenReturn(Optional.of(funds));
        service.refundPendingOrderOfLockedSeller(orderId, payment);
        assertThatThrownBy(() -> service.refundPendingOrderOfLockedSeller(orderId, payment))
                .isInstanceOf(AppException.class);
        assertThat(funds.getState()).isEqualTo(OrderFunds.State.REFUNDED);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.REFUNDED);
        assertThat(order.getCancelledBy()).isEqualTo(CancelledBy.ADMIN);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCESSFUL);
        verify(walletService).creditOrderAdminRefund(order.getBuyerId(), orderId,
                order.getOrderCode(), order.getTotalAmount());
    }

    @Test
    void pendingRefundRejectsUnsuccessfulPaymentBeforeTouchingFunds() {
        Payment paid = preparePaidOnlineOrder();
        Payment payment = Payment.builder().method(PaymentMethod.ONLINE_BANKING)
                .checkoutGroupId(paid.getCheckoutGroupId()).payerId(paid.getPayerId())
                .amount(paid.getAmount()).build();
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        assertThatThrownBy(() -> service.refundPendingOrderOfLockedSeller(orderId, payment))
                .isInstanceOf(AppException.class);
        verifyNoInteractions(fundsRepository, walletService);
    }

    @Test
    void releaseIfDue_creditsStoreOwnerWallet_evenWhenOrderHasLegacyStaffSellerId() {
        UUID orderId = UUID.randomUUID();
        UUID storeId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        Instant now = Instant.now();

        Order order = Order.builder()
                .buyerId(UUID.randomUUID())
                .sellerId(staffId)
                .storeId(storeId)
                .orderCode("ORD-10001")
                .totalAmount(BigDecimal.valueOf(1_500_000))
                .build();
        ReflectionTestUtils.setField(order, "id", orderId);
        order.setStatus(OrderStatus.COMPLETED);
        order.setReturnDeadline(now.minusSeconds(60));

        OrderFunds funds = new OrderFunds(orderId, BigDecimal.valueOf(1_500_000), now.minusSeconds(86_400));
        Store store = new Store(ownerId, "Vintage Shop", "desc", "123 Le Loi");
        ReflectionTestUtils.setField(store, "id", storeId);

        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(fundsRepository.findByOrderIdForUpdate(orderId)).thenReturn(Optional.of(funds));
        when(storeRepository.findById(storeId)).thenReturn(Optional.of(store));

        seller.setId(ownerId);
        when(userRepository.findById(ownerId)).thenReturn(Optional.of(seller));
        service.releaseIfDue(orderId, now);

        assertThat(funds.getState()).isEqualTo(OrderFunds.State.CAPTURED);
        verify(walletService).creditSellerPayout(
                ownerId, orderId, "ORD-10001", BigDecimal.valueOf(1_500_000));
    }

    @Test
    void releaseIfDue_creditsPersonalSellerWallet_whenOrderDoesNotBelongToStore() {
        UUID orderId = UUID.randomUUID();
        UUID personalSellerId = UUID.randomUUID();
        Instant now = Instant.now();

        Order order = Order.builder()
                .buyerId(UUID.randomUUID())
                .sellerId(personalSellerId)
                .storeId(null)
                .orderCode("ORD-10002")
                .totalAmount(BigDecimal.valueOf(500_000))
                .build();
        ReflectionTestUtils.setField(order, "id", orderId);
        order.setStatus(OrderStatus.COMPLETED);
        order.setReturnDeadline(now.minusSeconds(60));

        OrderFunds funds = new OrderFunds(orderId, BigDecimal.valueOf(500_000), now.minusSeconds(86_400));

        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(fundsRepository.findByOrderIdForUpdate(orderId)).thenReturn(Optional.of(funds));

        seller.setId(personalSellerId);
        when(userRepository.findById(personalSellerId)).thenReturn(Optional.of(seller));
        service.releaseIfDue(orderId, now);

        assertThat(funds.getState()).isEqualTo(OrderFunds.State.CAPTURED);
        verify(walletService).creditSellerPayout(
                personalSellerId, orderId, "ORD-10002", BigDecimal.valueOf(500_000));
        verifyNoInteractions(storeRepository);
    }

    @Test
    void refundCancelledOrder_creditsBuyerWalletAndMarksOrderAndFundsRefunded() {
        UUID orderId = UUID.randomUUID();
        UUID buyerId = UUID.randomUUID();
        Instant now = Instant.now();

        Order order = Order.builder()
                .buyerId(buyerId)
                .sellerId(UUID.randomUUID())
                .orderCode("ORD-10003")
                .totalAmount(BigDecimal.valueOf(900_000))
                .build();
        ReflectionTestUtils.setField(order, "id", orderId);
        order.setStatus(OrderStatus.SHIPPING);
        order.setPaidAt(now.minusSeconds(3600));

        OrderFunds funds = new OrderFunds(orderId, BigDecimal.valueOf(900_000), order.getPaidAt());

        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(fundsRepository.findByOrderIdForUpdate(orderId)).thenReturn(Optional.of(funds));

        service.refundCancelledOrder(orderId);

        assertThat(funds.getState()).isEqualTo(OrderFunds.State.REFUNDED);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.REFUNDED);
        assertThat(order.getCancelledAt()).isNotNull();
        verify(walletService).creditOrderAdminRefund(
                buyerId, orderId, "ORD-10003", BigDecimal.valueOf(900_000));
    }
}
