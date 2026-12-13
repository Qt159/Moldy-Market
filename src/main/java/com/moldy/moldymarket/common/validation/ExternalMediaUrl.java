package com.moldy.moldymarket.common.validation;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import java.lang.annotation.*;
import java.net.URI;

@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT, ElementType.TYPE_USE})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = ExternalMediaUrl.Validator.class)
public @interface ExternalMediaUrl {
    String message() default "A valid HTTPS media URL is required";
    Class<?>[] groups() default {};
    Class<? extends Payload>[] payload() default {};
    boolean allowLocalStorage() default false;

    class Validator implements ConstraintValidator<ExternalMediaUrl, String> {
        private boolean localStorage;

        @Override
        public void initialize(ExternalMediaUrl constraint) {
            localStorage = constraint.allowLocalStorage();
        }

        @Override
        public boolean isValid(String value, ConstraintValidatorContext context) {
            if (value == null || value.isEmpty()) return true;
            try {
                URI uri = URI.create(value);
                if (uri.getHost() == null || uri.getRawUserInfo() != null) return false;
                if ("https".equalsIgnoreCase(uri.getScheme())) return true;
                return localStorage && "http".equalsIgnoreCase(uri.getScheme())
                        && ("localhost".equalsIgnoreCase(uri.getHost()) || "127.0.0.1".equals(uri.getHost())
                        || "[::1]".equals(uri.getHost()));
            } catch (IllegalArgumentException exception) {
                return false;
            }
        }
    }
}
