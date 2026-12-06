package com.moldy.moldymarket.product.dto.admin;

import java.util.UUID;

public record UserRef(
        UUID id, String email, String fullName, String status
) {
}
