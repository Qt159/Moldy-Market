package com.moldy.moldymarket.product.dto.admin;

import java.util.UUID;

public record StoreRef(
        UUID id, String name, String status
) {
}
