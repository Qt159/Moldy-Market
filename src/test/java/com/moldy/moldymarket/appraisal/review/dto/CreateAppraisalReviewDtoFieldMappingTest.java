package com.moldy.moldymarket.appraisal.review.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.moldy.moldymarket.appraisal.review.dto.request.CreateAppraisalReviewDto;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class CreateAppraisalReviewDtoFieldMappingTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test void newFieldNames_deserialize_correctly() throws Exception {
        String json = """
            {"rating":5,"accuracy":4,"professionalism":3,"communication":5,"timeliness":4,"comment":"Great","recommend":true}
            """;
        CreateAppraisalReviewDto dto = mapper.readValue(json, CreateAppraisalReviewDto.class);
        assertThat(dto.rating()).isEqualTo(5);
        assertThat(dto.accuracy()).isEqualTo(4);
        assertThat(dto.professionalism()).isEqualTo(3);
        assertThat(dto.communication()).isEqualTo(5);
        assertThat(dto.timeliness()).isEqualTo(4);
        assertThat(dto.recommend()).isTrue();
    }

    @Test void legacyFieldNames_via_jsonAlias_work() throws Exception {
        String json = """
            {"rating":5,"accuracyScore":4,"professionalismScore":3,"communicationScore":5,"timelinessScore":4,"comment":"Good","recommend":true}
            """;
        CreateAppraisalReviewDto dto = mapper.readValue(json, CreateAppraisalReviewDto.class);
        assertThat(dto.accuracy()).isEqualTo(4);
        assertThat(dto.professionalism()).isEqualTo(3);
        assertThat(dto.communication()).isEqualTo(5);
        assertThat(dto.timeliness()).isEqualTo(4);
    }
}
