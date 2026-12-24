package com.moldy.moldymarket.payment.repository;

import com.moldy.moldymarket.payment.entity.PaymentTransaction;
import com.moldy.moldymarket.payment.enums.MatchStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PaymentTransactionRepository extends JpaRepository<PaymentTransaction, UUID> {
    boolean existsByProviderAndExternalId(String provider, String externalId);

    List<PaymentTransaction> findByExternalId(String externalId);

    Optional<PaymentTransaction> findByProviderAndExternalId(String provider, String externalId);

    Page<PaymentTransaction> findByMatchStatus(MatchStatus matchStatus, Pageable pageable);

    @Query("""
            select t from PaymentTransaction t
            where t.reconciliationRequired = true
              and t.matchStatus <> com.moldy.moldymarket.payment.enums.MatchStatus.REFUNDED
              and (:status is null or t.matchStatus = :status)
            """)
    Page<PaymentTransaction> findPendingReconciliation(@Param("status") MatchStatus status, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from PaymentTransaction t where t.id = :id")
    Optional<PaymentTransaction> findByIdForUpdate(@Param("id") UUID id);
}
