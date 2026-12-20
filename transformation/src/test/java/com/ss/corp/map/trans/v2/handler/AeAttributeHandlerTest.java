package com.ss.corp.map.trans.v2.handler;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

import com.ss.corp.map.trans.v2.entity.JobConfig;
import com.ss.corp.map.trans.v2.exception.TransformationException;

class AeAttributeHandlerTest {

    /** 1 of 9 tags (11%) may go; 3 of 8 (37.5%) is above 20% and fails the run; no limit = no check. */
    @Test
    void removedTagsAreLimitedByMaxDropPercent() {
        JobConfig job = new JobConfig();
        job.setJobCode("AE_ATTRIBUTE_LOAD");
        job.setMaxDropPercent(new BigDecimal("20"));
        assertDoesNotThrow(() -> AeAttributeHandler.checkDropLimit(job, 1, 9));
        assertThrows(TransformationException.class, () -> AeAttributeHandler.checkDropLimit(job, 3, 8));
        job.setMaxDropPercent(null);
        assertDoesNotThrow(() -> AeAttributeHandler.checkDropLimit(job, 8, 8));
    }
}
