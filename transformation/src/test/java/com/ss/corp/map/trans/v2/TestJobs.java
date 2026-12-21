package com.ss.corp.map.trans.v2;

import java.util.ArrayList;
import java.util.List;

import com.ss.corp.map.trans.v2.entity.ColumnConfig;
import com.ss.corp.map.trans.v2.entity.FilterConfig;
import com.ss.corp.map.trans.v2.entity.JobConfig;
import com.ss.corp.map.trans.v2.entity.JoinCondition;
import com.ss.corp.map.trans.v2.entity.JoinConfig;
import com.ss.corp.map.trans.v2.entity.SourceConfig;
import com.ss.corp.map.trans.v2.model.JobDefinition;

/**
 * Small config builders shared by the tests, so each test reads like the config rows it uses.
 * The two sample jobs copy the real config: EST_MODEL_MAPPING (from demo/09) and AE_ATTRIBUTE_LOAD (from demo/07).
 */
public final class TestJobs {

    private TestJobs() {
    }

    /** One transformation_job_config row. */
    public static JobConfig job(String jobCode, String jobType, String table, String loadMode, String... keys) {
        JobConfig job = new JobConfig();
        job.setJobCode(jobCode);
        job.setJobType(jobType);
        job.setEntityType(jobCode);
        job.setTargetSchema("aur_map_test");
        job.setTargetTable(table);
        job.setBusinessKeyColumns(keys);
        job.setLoadMode(loadMode);
        job.setEnabled(true);
        job.setConfigVersion(1);
        return job;
    }

    /** One transformation_source_config row. */
    public static SourceConfig source(String alias, String role, String schema, String table, String latestMode,
            String businessKey, String snapshot) {
        SourceConfig source = new SourceConfig();
        source.setAlias(alias);
        source.setRole(role);
        source.setSourceSchema(schema);
        source.setSourceTable(table);
        source.setLatestMode(latestMode);
        source.setBusinessKeyColumn(businessKey);
        source.setSnapshotColumn(snapshot);
        source.setEnabled(true);
        return source;
    }

    /** One transformation_column_config row. */
    public static ColumnConfig column(String alias, String sourceColumn, String target, String transform,
            String constant) {
        ColumnConfig column = new ColumnConfig();
        column.setSourceAlias(alias);
        column.setSourceColumn(sourceColumn);
        column.setTargetColumn(target);
        column.setTransform(transform);
        column.setConstantValue(constant);
        return column;
    }

    /** One transformation_filter_config row. */
    public static FilterConfig filter(String alias, String column, String operator, boolean ignoreCase,
            String... values) {
        FilterConfig filter = new FilterConfig();
        filter.setSourceAlias(alias);
        filter.setSourceColumn(column);
        filter.setOperator(operator);
        filter.setFilterValues(values);
        filter.setCaseInsensitive(ignoreCase);
        return filter;
    }

    /** One transformation_join_config row. */
    public static JoinConfig join(long id, int ordinal, String left, String right, String type) {
        JoinConfig join = new JoinConfig();
        join.setId(id);
        join.setJoinOrdinal(ordinal);
        join.setLeftAlias(left);
        join.setRightAlias(right);
        join.setJoinType(type);
        return join;
    }

    /** One transformation_join_condition row. */
    public static JoinCondition condition(long joinId, String left, String right, String normalize,
            String leftFormat, String rightFormat) {
        JoinCondition condition = new JoinCondition();
        condition.setJoinId(joinId);
        condition.setLeftColumn(left);
        condition.setRightColumn(right);
        condition.setNormalize(normalize);
        condition.setLeftFormat(leftFormat);
        condition.setRightFormat(rightFormat);
        return condition;
    }

    /** EST_MODEL_MAPPING as in demo/09: MODEL -> RMG -> EMP -> EST, LIST joins, evidence counts employees. */
    public static JobDefinition estModelMapping() {
        JobConfig job = job("EST_MODEL_MAPPING", "MAPPING", "est_model_mapping", "SYNC",
                "business_function_id", "model_id");
        return new JobDefinition(job,
                List.of(source("MODEL", "DRIVER", "aur_map_test", "model_master", "ALL_ROWS", null, null),
                        source("RMG", "JOINED", "audit_foundational", "rmg_model_inventory_g", "PER_KEY_LATEST",
                                "model_id", "as_of_date"),
                        source("EMP", "JOINED", "audit_foundational", "archer_or_employee_mapping_g",
                                "COMPLETE_SNAPSHOT", null, "as_of_date"),
                        source("EST", "JOINED", "aur_map_test", "est_master", "ALL_ROWS", null, null)),
                new ArrayList<>(List.of(
                        column("EST", "est_business_func_id", "business_function_id", "DIRECT", null),
                        column("MODEL", "model_id", "model_id", "DIRECT", null),
                        column("EMP", "employee_id", "evidence", "EVIDENCE", "{\"ruleCode\": \"EST_MODEL_OWNER_MAPPING\"}"))),
                new ArrayList<>(List.of(filter("MODEL", "is_active", "EQ", true, "true"),
                        filter("EMP", "employee_status", "EQ", true, "A"),
                        filter("EST", "is_active", "EQ", true, "true"))),
                List.of(join(1, 1, "MODEL", "RMG", "INNER"), join(2, 2, "RMG", "EMP", "INNER"),
                        join(3, 3, "EMP", "EST", "INNER")),
                new ArrayList<>(List.of(condition(1, "model_id", "model_id", "LIST", "VALUE", "VALUE"),
                        condition(2, "model_owners", "employee_name", "LIST", "FIRST_ONLY", "FIRST_LAST"),
                        condition(3, "service_id", "est_service_id", "LIST", "VALUE", "VALUE"))));
    }

    /** AE_ATTRIBUTE_LOAD as in demo/07 and 11: HANDLER job, AE lookup source without a join. */
    public static JobDefinition aeAttributeLoad() {
        JobConfig job = job("AE_ATTRIBUTE_LOAD", "MAPPING", "auditable_entity_attributes", "HANDLER",
                "ae_id", "ae_internal_id", "attr_type", "source_attr_id");
        job.setHandlerKey("ae_attribute");
        List<ColumnConfig> columns = new ArrayList<>();
        for (String name : List.of("ae_id", "ae_internal_id", "attr_type", "attr_name", "attr_status", "source_attr_id",
                "attr_desc", "label_names", "custom_column_1", "custom_column_2", "custom_column_3", "custom_column_4",
                "custom_column_5")) {
            columns.add(column("AE_ATTR", name, name, "TRIM", null));
        }
        return new JobDefinition(job,
                List.of(source("AE_ATTR", "DRIVER", "aur_shared_foundational", "msi_ae_attributes_g", "ALL_ROWS", null,
                                null),
                        source("AE", "JOINED", "aur_map_test", "auditable_entity", "ALL_ROWS", null, null)),
                columns, new ArrayList<>(), List.of(), List.of());
    }
}
