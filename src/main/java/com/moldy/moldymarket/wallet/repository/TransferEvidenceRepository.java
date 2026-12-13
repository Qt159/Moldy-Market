package com.moldy.moldymarket.wallet.repository;

import com.moldy.moldymarket.wallet.entity.TransferEvidence;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TransferEvidenceRepository extends JpaRepository<TransferEvidence, UUID> {
    Optional<TransferEvidence> findByReferenceTypeAndReferenceId(String referenceType, String referenceId);

    boolean existsByReferenceTypeAndReferenceId(String referenceType, String referenceId);

    @Query("select e from TransferEvidence e where e.referenceId in :ids")
    List<TransferEvidence> findAllByReferenceIdIn(@Param("ids") Collection<String> ids);
}
