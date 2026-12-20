package com.ss.corp.map.trans.v2.entity;

import java.math.BigDecimal;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/** One row of transformation_job_config: what to load, where to, and how. */
@Getter
@Setter
@Entity
@Table(name = "transformation_job_config", schema = Tables.SCHEMA)
public class JobConfig {

    @Id
    @Column(name = "job_code")
    private String jobCode;

    @Column(name = "module_code")
    private String moduleCode;

    /** e.g. LEGAL_ENTITY. Used in the audit tran_type: ATTRIBUTE_TRANSFORM_LEGAL_ENTITY. */
    @Column(name = "entity_type")
    private String entityType;

    /** MASTER or MAPPING. */
    @Column(name = "job_type")
    private String jobType;

    @Column(name = "target_schema")
    private String targetSchema;

    @Column(name = "target_table")
    private String targetTable;

    /** Target columns that identify a row, e.g. {le_code}. */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "business_key_column", columnDefinition = "text[]")
    private String[] businessKeyColumns;

    /** Optional "col [ASC|DESC], ..." that picks the first row when a key has several. */
    @Column(name = "latest_row_order")
    private String latestRowOrder;

    /** SYNC, UPSERT, FULL_RELOAD, or HANDLER (the job's handler writes the target; the engine only reads the source). */
    @Column(name = "load_mode")
    private String loadMode;

    @Column(name = "min_row_count")
    private Integer minRowCount;

    @Column(name = "max_drop_percent")
    private BigDecimal maxDropPercent;

    @Column(name = "enabled")
    private boolean enabled;

    /** Optional extra step after the SQL load. Null for plain jobs. */
    @Column(name = "handler_key")
    private String handlerKey;

    /** Optional: a status column SYNC also sets when it deactivates a row, e.g. ae_status. */
    @Column(name = "inactive_status_column")
    private String inactiveStatusColumn;

    /** The value written to inactive_status_column, e.g. Inactive. */
    @Column(name = "inactive_status_value")
    private String inactiveStatusValue;

    @Column(name = "config_version")
    private Integer configVersion;
}
