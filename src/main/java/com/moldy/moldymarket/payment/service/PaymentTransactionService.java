package com.moldy.moldymarket.payment.service;

import com.moldy.moldymarket.payment.entity.PaymentTransaction;
import com.moldy.moldymarket.payment.mapper.PaymentTransactionMapper;
import com.moldy.moldymarket.payment.repository.PaymentTransactionRepository;
import com.moldy.moldymarket.payment.webhook.IncomingTransfer;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PaymentTransactionService {
    private final PaymentTransactionRepository paymentTransactionRepository;
    private final PaymentTransactionMapper paymentTransactionMapper;
    private final PaymentProcessingService paymentProcessingService;

    @Transactional(timeout = 20)
    public void process(IncomingTransfer incomingTransfer) {
        PaymentTransaction existing = paymentTransactionRepository
                .findByProviderAndExternalId(incomingTransfer.provider(), incomingTransfer.externalId())
                .orElse(null);
        if (existing != null) {
            paymentProcessingService.processTransaction(existing.getId());
            return;
        }

        PaymentTransaction transaction;
        try {
            transaction = paymentTransactionRepository.saveAndFlush(
                    paymentTransactionMapper.toPaymentTransaction(incomingTransfer));
        } catch (DataIntegrityViolationException duplicate) {
            throw duplicate;
        }
        paymentProcessingService.processTransaction(transaction.getId());
    }

    @Transactional(readOnly = true)
    public boolean alreadyReceived(String provider, String externalId) {
        return paymentTransactionRepository.existsByProviderAndExternalId(provider, externalId);
    }
}
