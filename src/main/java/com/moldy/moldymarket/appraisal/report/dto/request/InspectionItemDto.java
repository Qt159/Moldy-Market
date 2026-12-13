package com.moldy.moldymarket.appraisal.report.dto.request;

import com.moldy.moldymarket.appraisal.report.enums.InspectionResult;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

public record InspectionItemDto(
        @NotBlank @Size(max = 120) String name,
        @NotNull InspectionResult result,
        @Size(max = 2000) String observation,
        @Size(max = 10) List<@NotNull UUID> evidenceFileIds) { }
