package com.moldy.moldymarket.pricing.reference.repository;

import com.moldy.moldymarket.pricing.entity.ReferencePriceEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ReferencePriceRepository extends JpaRepository<ReferencePriceEntity, UUID>, JpaSpecificationExecutor<ReferencePriceEntity> {
    Optional<ReferencePriceEntity> findByBrandAndModelName(String brand, String modelName);

    List<ReferencePriceEntity> findByCategoryId(UUID categoryId);
    
    boolean existsByBrandAndModelName(String brand, String modelName);
}
