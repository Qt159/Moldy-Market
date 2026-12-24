package com.moldy.moldymarket.wallet.repository;

import com.moldy.moldymarket.wallet.entity.WalletTransaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface WalletTransactionRepository extends JpaRepository<WalletTransaction, Long> {
    boolean existsByIdempotencyKey(String idempotencyKey);
    boolean existsByReferenceTypeAndReferenceId(String referenceType, String referenceId);

    Optional<WalletTransaction> findByIdempotencyKey(String idempotencyKey);

    List<WalletTransaction> findAllByWalletIdOrderByCreatedAtDesc(Long walletId);

}
