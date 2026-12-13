package com.moldy.moldymarket.user.dto.request;

import com.moldy.moldymarket.user.validation.BcryptPassword;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.hibernate.annotations.Struct;

public record ChangePasswordRequest(

        @NotBlank(message = "Current password is required")
        @BcryptPassword
        String currentPassword,

        @NotBlank(message = "New password is required")
        @Size(min = 8, message = "New password must be at least 8 characters")
        @BcryptPassword
        String newPassword
) {
}
