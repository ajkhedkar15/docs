package com.ss.corp.map.trans.v2.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/** One row of transformation_audit: one run of one job. */
@Getter
@Setter
@Entity
@Table(name = "transformation_audit", schema = Tables.SCHEMA)
public class AuditRecord {

    @Id
    @Column(name = "tran_id")
    private String tranId;

    @Column(name = "tran_type")
    private String tranType;

    @Column(name = "job_code")
    private String jobCode;

    /** RUNNING, SUCCESS or FAILED. */
    @Column(name = "status")
    private String status;

    @Column(name = "started_on")
    private LocalDateTime startedOn;

    @Column(name = "completed_on")
    private LocalDateTime completedOn;

    @Column(name = "total_time_taken_mins")
    private BigDecimal totalTimeTakenMins;

    @Column(name = "success_count")
    private int successCount;

    @Column(name = "failed_count")
    private int failedCount;

    @Column(name = "inserted_count")
    private Integer insertedCount;

    @Column(name = "updated_count")
    private Integer updatedCount;

    @Column(name = "unchanged_count")
    private Integer unchangedCount;

    @Column(name = "deactivated_count")
    private Integer deactivatedCount;

    @Column(name = "rejected_count")
    private Integer rejectedCount;

    /** JSON array: [] on success, [{"job_code":..,"error":..}] on failure. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "details", columnDefinition = "jsonb")
    private String details;

    /** JSON object: snapshot used per source, e.g. {"le":"2026-12-07"}. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "snapshot_info", columnDefinition = "jsonb")
    private String snapshotInfo;

    @Column(name = "config_version")
    private Integer configVersion;
}
