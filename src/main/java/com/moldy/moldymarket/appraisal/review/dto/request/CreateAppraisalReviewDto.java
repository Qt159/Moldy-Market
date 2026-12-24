package com.moldy.moldymarket.appraisal.review.dto.request;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateAppraisalReviewDto(

    @NotNull
    @Min(1)
    @Max(5)
    Integer rating,

    @NotNull
    @Min(1)
    @Max(5)
    @JsonAlias("accuracy")
    Integer accuracyScore,

    @NotNull
    @Min(1)
    @Max(5)
    @JsonAlias("professionalism")
    Integer professionalismScore,

    @NotNull
    @Min(1)
    @Max(5)
    @JsonAlias("communication")
    Integer communicationScore,

    @NotNull
    @Min(1)
    @Max(5)
    @JsonAlias("timeliness")
    Integer timelinessScore,

    @Size(max = 2000)
    String comment,

    @NotNull
    Boolean recommend

) {
}
