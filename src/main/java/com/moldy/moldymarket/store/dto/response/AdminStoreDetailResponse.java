package com.moldy.moldymarket.store.dto.response;

import com.moldy.moldymarket.store.entity.StoreStatus;

import java.time.Instant;
import java.util.UUID;

public record AdminStoreDetailResponse(
        UUID id,
        String name,
        String description,
        String pickupAddress,
        String logoUrl,
        StoreStatus status,
        UUID ownerId,
        String ownerName,
        String ownerEmail,
        String ownerPhone,
        Instant createdAt
) {}
