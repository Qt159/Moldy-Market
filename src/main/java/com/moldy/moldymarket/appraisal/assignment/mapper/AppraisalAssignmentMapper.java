package com.moldy.moldymarket.appraisal.assignment.mapper;

import com.moldy.moldymarket.appraisal.assignment.dto.response.AppraisalAssignmentResponse;
import com.moldy.moldymarket.appraisal.assignment.entity.AppraisalAssignment;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface AppraisalAssignmentMapper {
    @Mapping(target = "appraiserProfileId", ignore = true)
    @Mapping(target = "appraiserName", ignore = true)
    @Mapping(target = "appraiserAvatarUrl", ignore = true)
    @Mapping(target = "appraiserRating", ignore = true)
    @Mapping(target = "appraiserReviewCount", ignore = true)
    @Mapping(target = "appraiserCompletedCount", ignore = true)
    @Mapping(target = "appraiserSpecialties", ignore = true)
    @Mapping(target = "listingTitle", ignore = true)
    @Mapping(target = "listingThumbnailUrl", ignore = true)
    @Mapping(target = "expectedPrice", ignore = true)
    @Mapping(target = "requestDeadline", ignore = true)
    @Mapping(target = "latestReportStatus", ignore = true)
    @Mapping(target = "latestAssessedValue", ignore = true)
    AppraisalAssignmentResponse toResponse(AppraisalAssignment assignment);
}