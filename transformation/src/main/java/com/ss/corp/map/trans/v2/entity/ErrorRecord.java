package com.ss.corp.map.trans.v2.entity;

import java.time.OffsetDateTime;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/** One row of transformation_error: a record of a run that was rejected, duplicated or failed. */
@Getter
@Setter
@Entity
@Table(name = "transformation_error", schema = Tables.SCHEMA)
public class ErrorRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "tran_id")
    private String tranId;

    @Column(name = "job_code")
    private String jobCode;

    @Column(name = "business_key")
    private String businessKey;

    /** MISSING_KEY, DUPLICATE_KEY, FEED_INCOMPLETE, VOLUME_CHANGE, ... (see the table's CHECK constraint). */
    @Column(name = "error_type")
    private String errorType;

    @Column(name = "error_detail")
    private String errorDetail;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "source_row", columnDefinition = "jsonb")
    private String sourceRow;

    @Column(name = "reviewed")
    private boolean reviewed;

    @Column(name = "created_on")
    private OffsetDateTime createdOn;
}
