package com.moldy.moldymarket.payment.service;

import com.moldy.moldymarket.payment.entity.PaymentTransaction;
import com.moldy.moldymarket.payment.mapper.PaymentTransactionMapper;
import com.moldy.moldymarket.payment.repository.PaymentTransactionRepository;
import com.moldy.moldymarket.payment.webhook.IncomingTransfer;
import com.moldy.moldymarket.payment.enums.TransferType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentTransactionServiceTest {
    @Mock PaymentTransactionRepository repository;
    @Mock PaymentTransactionMapper mapper;
    @Mock PaymentProcessingService processingService;

    PaymentTransactionService service;

    @BeforeEach
    void setUp() {
        service = new PaymentTransactionService(repository, mapper, processingService);
    }

    @Test
    void newWebhookIsPersistedThenSentToAtomicProcessor() {
        IncomingTransfer transfer = incoming();
        PaymentTransaction transaction = new PaymentTransaction();
        ReflectionSetId(transaction, UUID.randomUUID());
        when(repository.findByProviderAndExternalId("sepay", transfer.externalId())).thenReturn(Optional.empty());
        when(mapper.toPaymentTransaction(transfer)).thenReturn(transaction);
        when(repository.saveAndFlush(transaction)).thenReturn(transaction);

        service.process(transfer);

        verify(processingService).processTransaction(transaction.getId());
    }

    @Test
    void duplicateWebhookOnlyReprocessesExistingTransaction() {
        IncomingTransfer transfer = incoming();
        PaymentTransaction transaction = new PaymentTransaction();
        UUID id = UUID.randomUUID();
        ReflectionSetId(transaction, id);
        when(repository.findByProviderAndExternalId("sepay", transfer.externalId())).thenReturn(Optional.of(transaction));

        service.process(transfer);

        verify(processingService).processTransaction(id);
    }

    private IncomingTransfer incoming() {
        return new IncomingTransfer("sepay", UUID.randomUUID().toString(), Instant.now(),
                "0123456789", "SEPAY", null, "MM12345678", null,
                "MM12345678", TransferType.IN, BigDecimal.valueOf(100000), null, "{}");
    }

    private void ReflectionSetId(PaymentTransaction transaction, UUID id) {
        org.springframework.test.util.ReflectionTestUtils.setField(transaction, "id", id);
    }
}
