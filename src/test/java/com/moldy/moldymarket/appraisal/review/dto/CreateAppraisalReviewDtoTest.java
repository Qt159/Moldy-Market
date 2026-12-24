package com.moldy.moldymarket.appraisal.review.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.moldy.moldymarket.appraisal.review.dto.request.CreateAppraisalReviewDto;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class CreateAppraisalReviewDtoTest {

    private static ObjectMapper objectMapper;
    private static Validator validator;

    @BeforeAll
    static void setUpAll() {
        objectMapper = new ObjectMapper();
        ValidatorFactory factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    // -------------------------------------------------------------------------
    // Test 1: short field aliases deserialise correctly
    // -------------------------------------------------------------------------
    @Test
    void deserialize_shortFieldAliases_accuracy_professionalism_etc() throws Exception {
        String json = """
                {
                  "rating": 5,
                  "accuracy": 4,
                  "professionalism": 3,
                  "communication": 5,
                  "timeliness": 4,
                  "comment": "Great",
                  "recommend": true
                }
                """;

        CreateAppraisalReviewDto dto = objectMapper.readValue(json, CreateAppraisalReviewDto.class);

        assertThat(dto.rating()).isEqualTo(5);
        assertThat(dto.accuracyScore()).isEqualTo(4);
        assertThat(dto.professionalismScore()).isEqualTo(3);
        assertThat(dto.communicationScore()).isEqualTo(5);
        assertThat(dto.timelinessScore()).isEqualTo(4);
        assertThat(dto.comment()).isEqualTo("Great");
        assertThat(dto.recommend()).isTrue();
    }

    // -------------------------------------------------------------------------
    // Test 2: canonical *Score fields also map to the same fields
    // -------------------------------------------------------------------------
    @Test
    void deserialize_canonicalScoreFields() throws Exception {
        String json = """
                {
                  "rating": 5,
                  "accuracyScore": 4,
                  "professionalismScore": 3,
                  "communicationScore": 5,
                  "timelinessScore": 4,
                  "comment": "Good",
                  "recommend": true
                }
                """;

        CreateAppraisalReviewDto dto = objectMapper.readValue(json, CreateAppraisalReviewDto.class);

        assertThat(dto.accuracyScore()).isEqualTo(4);
        assertThat(dto.professionalismScore()).isEqualTo(3);
        assertThat(dto.communicationScore()).isEqualTo(5);
        assertThat(dto.timelinessScore()).isEqualTo(4);
    }

    // -------------------------------------------------------------------------
    // Test 3: null rating triggers @NotNull violation
    // -------------------------------------------------------------------------
    @Test
    void validation_rejectsNullRating() {
        // accuracy=1 so only rating is invalid
        CreateAppraisalReviewDto dto = new CreateAppraisalReviewDto(null, 1, 1, 1, 1, null, true);

        Set<ConstraintViolation<CreateAppraisalReviewDto>> violations = validator.validate(dto);

        assertThat(violations).isNotEmpty();
        assertThat(violations).anyMatch(v -> v.getPropertyPath().toString().equals("rating"));
    }

    // -------------------------------------------------------------------------
    // Test 4: accuracy > 5 triggers @Max violation
    // -------------------------------------------------------------------------
    @Test
    void validation_rejectsScoreOutOfRange() {
        CreateAppraisalReviewDto dto = new CreateAppraisalReviewDto(5, 6, 3, 5, 4, null, true);

        Set<ConstraintViolation<CreateAppraisalReviewDto>> violations = validator.validate(dto);

        assertThat(violations).isNotEmpty();
        assertThat(violations).anyMatch(v -> v.getPropertyPath().toString().equals("accuracyScore"));
    }
}
