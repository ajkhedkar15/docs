package com.ss.corp.map.trans.v2.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/** One row of transformation_source_config: a table the job reads from. */
@Getter
@Setter
@Entity
@Table(name = "transformation_source_config", schema = Tables.SCHEMA)
public class SourceConfig {

    @Id
    @Column(name = "id")
    private Long id;

    @Column(name = "job_code")
    private String jobCode;

    /** Short name used by columns, filters and joins, e.g. LE or MSI_LE. */
    @Column(name = "alias")
    private String alias;

    @Column(name = "source_schema")
    private String sourceSchema;

    @Column(name = "source_table")
    private String sourceTable;

    /** DRIVER (defines the rows) or JOINED (adds columns). */
    @Column(name = "role")
    private String role;

    /** Needed for PER_KEY_LATEST. */
    @Column(name = "business_key_column")
    private String businessKeyColumn;

    /** COMPLETE_SNAPSHOT, PER_KEY_LATEST or ALL_ROWS. */
    @Column(name = "latest_mode")
    private String latestMode;

    /** e.g. as_of_date. Needed unless ALL_ROWS. */
    @Column(name = "snapshot_column")
    private String snapshotColumn;

    @Column(name = "enabled")
    private boolean enabled;
}
