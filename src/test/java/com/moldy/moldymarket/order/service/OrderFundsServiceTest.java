package com.moldy.moldymarket.order.service;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.storage.enums.FilePurpose;
import com.moldy.moldymarket.common.storage.service.FileStorageService;
import com.moldy.moldymarket.order.entity.Order;
import com.moldy.moldymarket.order.entity.OrderFunds;
import com.moldy.moldymarket.order.enums.OrderStatus;
import com.moldy.moldymarket.order.event.SellerSettlementCompletedEvent;
import com.moldy.moldymarket.order.repository.OrderFundsRepository;
import com.moldy.moldymarket.order.repository.OrderRepository;
import com.moldy.moldymarket.user.entity.User;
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
    @DisplayName("Does not complete settlement when evidence validation fails")
    void completeBankTransfer_doesNotComplete_whenEvidenceValidationFails() {
        funds.requestBankTransfer(
                "Vietcombank",
                "0123456789",
                "Settlement Seller",
                now.minusSeconds(10)
        );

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

}