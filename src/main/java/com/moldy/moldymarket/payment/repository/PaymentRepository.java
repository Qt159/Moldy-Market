package com.moldy.moldymarket.payment.repository;

import com.moldy.moldymarket.payment.entity.Payment;
import com.moldy.moldymarket.payment.entity.PaymentTransaction;
import com.moldy.moldymarket.payment.enums.PaymentStatus;
import com.moldy.moldymarket.payment.enums.PaymentMethod;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PaymentRepository extends JpaRepository<Payment, UUID> {
    Optional<Payment> findByPaymentCode(String paymentCode);
    List<Payment> findAllByPaymentCodeIn(Collection<String> paymentCodes);
    @Query("select p.checkoutGroupId from Payment p where p.paymentCode = :code")
    Optional<UUID> findCheckoutGroupIdByPaymentCode(@Param("code") String code);
    List<Payment> findAllByPayerIdOrderByCreatedAtDesc(UUID payerId);
    //Optional<Payment> findFirstByOrderIdOrderByCreatedAtDesc(UUID orderId);

    Optional<Payment> findByCheckoutGroupId(UUID checkoutGroupId);

    List<Payment> findAllByCheckoutGroupIdIn(Collection<UUID> checkoutGroupIds);



    @Query("select p from Payment p where p.checkoutGroupId = :checkoutGroupId and p.status = :paymentStatus")
    Optional<Payment> findByCheckoutGroupIdAndStatus(@Param("checkoutGroupId") UUID checkoutGroupId, @Param("paymentStatus") PaymentStatus paymentStatus);

    @Query("select p.status from Payment p where p.id = :id")
    PaymentStatus findStatusById(@Param("id") UUID id);

    @Modifying(flushAutomatically = true)
    @Query("""
        update Payment p
            set p.status = com.moldy.moldymarket.payment.enums.PaymentStatus.SUCCESSFUL,
                p.paidAt = :now, p.updatedAt = :now,
                p.paymentTransaction = :paymentTransaction,
                p.version = p.version + 1
        where p.id = :id 
            and p.status = com.moldy.moldymarket.payment.enums.PaymentStatus.PENDING
    """)
    int markPaid(@Param("id") UUID id, @Param("paymentTransaction") PaymentTransaction paymentTransaction, @Param("now") Instant now);

    @Query("select p from Payment p where p.method = com.moldy.moldymarket.payment.enums.PaymentMethod.ONLINE_BANKING and p.status = com.moldy.moldymarket.payment.enums.PaymentStatus.PENDING and p.createdAt < :cutoff")
    List<Payment> findPendingOnlinePaymentsOlderThan(@Param("cutoff") Instant cutoff, org.springframework.data.domain.Pageable pageable);

    @Query("select count(p) from Payment p where p.method = :method and p.status = :status")
    long countByMethodAndStatus(@Param("method") PaymentMethod method, @Param("status") PaymentStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.checkoutGroupId = :checkoutGroupId")
    Optional<Payment> findByCheckoutGroupIdForUpdate(
            @Param("checkoutGroupId") UUID checkoutGroupId
    );
}
