package com.ss.corp.map.trans.v2.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import com.ss.corp.map.trans.v2.TestJobs;
import com.ss.corp.map.trans.v2.exception.TransformationException;
import com.ss.corp.map.trans.v2.model.JobDefinition;
import com.ss.corp.map.trans.v2.model.RunResult.HandlerError;
import com.ss.corp.map.trans.v2.sql.JobSql;

/** The 5 steps of AeAttributeHandler, with the database mocked: what runs, with which values, and when it stops. */
@SuppressWarnings("unchecked")
class AeAttributeHandlerFlowTest {

    private NamedParameterJdbcTemplate jdbc;
    private AeAttributeHandler handler;
    private JobDefinition definition;

    @BeforeEach
    void setUp() {
        jdbc = mock(NamedParameterJdbcTemplate.class);
        handler = new AeAttributeHandler(jdbc, new JobSql());
        definition = TestJobs.aeAttributeLoad();
        when(jdbc.update(contains("CREATE TEMP TABLE"), anyMap())).thenReturn(10);             // 1. 10 tags
        when(jdbc.query(contains("ae_attribute_resolution_config"), anyMap(), any(RowMapper.class)))
                .thenReturn(List.of());                                                          // 2. no rules
        when(jdbc.queryForMap(contains("WITH written"), anyMap()))
                .thenReturn(Map.of("inserted", 3L, "updated", 2L, "tags", 9L));                  // 3. upsert
        when(jdbc.queryForMap(contains("AS removed"), anyMap()))
                .thenReturn(Map.of("removed", 1L, "current", 20L));                              // 4. 1 of 20 gone
        when(jdbc.update(contains("SET attr_status = :inactive"), anyMap())).thenReturn(1);
        when(jdbc.query(contains("AS error_type"), anyMap(), any(RowMapper.class)))
                .thenReturn(List.of(new HandlerError("UNMATCHED", "AE1 | Legal Entity | 00999", "No row")));
        when(jdbc.queryForMap(contains("AS written_inactive"), anyMap())).thenReturn(Map.of("total", 10L));
    }

    @Test
    void runsTheFiveStepsAndReturnsTheirCounts() {
        HandlerResult result = handler.afterLoad(definition, "run-1");
        assertThat(result.inserted()).isEqualTo(3);
        assertThat(result.updated()).isEqualTo(2);
        assertThat(result.unchanged()).isEqualTo(4);          // 9 written - 3 inserted - 2 updated
        assertThat(result.deactivated()).isEqualTo(1);
        assertThat(result.errors()).extracting(HandlerError::errorType).containsExactly("UNMATCHED");
        assertThat(result.summary()).startsWith("tags=10").contains("written Inactive=");
    }

    @Test
    void tagsMissingFromTheMasterGetTheDefaultInactiveStatus() {
        handler.afterLoad(definition, "run-1");
        assertThat(upsertParams()).containsEntry("inactive", "Inactive").containsEntry("tid", "run-1");
    }

    @Test
    void tagsMissingFromTheMasterGetTheJobsInactiveStatus() {
        definition.job().setInactiveStatusValue("Disabled");
        handler.afterLoad(definition, "run-1");
        assertThat(upsertParams()).containsEntry("inactive", "Disabled");
    }

    @Test
    void tooManyRemovedTagsStopTheRunBeforeAnyIsSetInactive() {
        definition.job().setMaxDropPercent(new BigDecimal("2"));      // 1 of 20 = 5% > 2%
        assertThatThrownBy(() -> handler.afterLoad(definition, "run-1"))
                .isInstanceOf(TransformationException.class).hasMessageContaining("max_drop_percent");
        verify(jdbc, never()).update(contains("SET attr_status = :inactive"), anyMap());
    }

    @Test
    void missingColumnConfigRowsStopTheRunWithTheirNames() {
        definition.columns().removeIf(column -> column.getTargetColumn().equals("label_names"));
        assertThatThrownBy(() -> handler.afterLoad(definition, "run-1"))
                .isInstanceOf(TransformationException.class).hasMessageContaining("label_names");
        verifyNoInteractions(jdbc);
    }

    @Test
    void aRuleResolvesItsTagsAgainstTheMasterOfItsMasterJob() throws Exception {
        whenRule("Legal Entity", "DIRECT", "source_attr_id", "legal_entity_master", "le_code");
        when(jdbc.queryForList(contains("WHERE job_type = 'MASTER'"), eq(Map.of("table", "legal_entity_master"))))
                .thenReturn(List.of(Map.of("target_schema", "aur_map_test", "key_column", "le_code", "key_parts", 1)));
        handler.afterLoad(definition, "run-1");
        ArgumentCaptor<MapSqlParameterSource> params = ArgumentCaptor.forClass(MapSqlParameterSource.class);
        verify(jdbc).update(contains("LEFT JOIN \"aur_map_test\".\"legal_entity_master\" m"), params.capture());
        assertThat(params.getValue().getValues()).containsEntry("attrType", "Legal Entity").containsEntry("method", "DIRECT");
    }

    @Test
    void aRuleWithAnUnknownMethodIsAConfigError() throws Exception {
        whenRule("Legal Entity", "FUZZY", "source_attr_id", "legal_entity_master", "le_code");
        assertThatThrownBy(() -> handler.afterLoad(definition, "run-1")).hasMessageContaining("method must be one of");
    }

    @Test
    void aRuleOnAFieldTheJobDoesNotReadIsAConfigError() throws Exception {
        whenRule("Legal Entity", "DIRECT", "le_number", "legal_entity_master", "le_code");
        assertThatThrownBy(() -> handler.afterLoad(definition, "run-1")).hasMessageContaining("source_field le_number");
    }

    @Test
    void aRuleOnATableNoMasterJobLoadsIsAConfigError() throws Exception {
        whenRule("Legal Entity", "DIRECT", "source_attr_id", "unknown_master", "code");
        when(jdbc.queryForList(anyString(), anyMap())).thenReturn(List.of());
        assertThatThrownBy(() -> handler.afterLoad(definition, "run-1"))
                .hasMessageContaining("must be the target of exactly one MASTER job");
    }

    /** The upsert's parameters. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> upsertParams() {
        ArgumentCaptor<Map<String, Object>> params = ArgumentCaptor.forClass(Map.class);
        verify(jdbc).queryForMap(contains("WITH written"), params.capture());
        return params.getValue();
    }

    /** Makes the rules query return one row, run through the handler's own row mapper. */
    @SuppressWarnings("unchecked")
    private void whenRule(String attrType, String method, String field, String table, String column) throws Exception {
        ResultSet row = mock(ResultSet.class);
        when(row.getString("attr_type")).thenReturn(attrType);
        when(row.getString("method")).thenReturn(method);
        when(row.getString("source_field")).thenReturn(field);
        when(row.getString("master_table")).thenReturn(table);
        when(row.getString("master_column")).thenReturn(column);
        when(jdbc.query(contains("ae_attribute_resolution_config"), anyMap(), any(RowMapper.class)))
                .thenAnswer(call -> List.of(((RowMapper<Object>) call.getArgument(2)).mapRow(row, 0)));
    }
}
