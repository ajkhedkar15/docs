package com.ss.corp.map.trans.v2.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/** One row of transformation_column_config: target column = transform(source alias.column) or a constant. */
@Getter
@Setter
@Entity
@Table(name = "transformation_column_config", schema = Tables.SCHEMA)
public class ColumnConfig {

    @Id
    @Column(name = "id")
    private Long id;

    @Column(name = "job_code")
    private String jobCode;

    @Column(name = "source_alias")
    private String sourceAlias;

    @Column(name = "source_column")
    private String sourceColumn;

    @Column(name = "target_column")
    private String targetColumn;

    /** DIRECT, TRIM, NULLIF_EMPTY, UPPER, LOWER, REMOVE_COMMAS, YES_NO, CONSTANT, NOT_BLANK. */
    @Column(name = "transform")
    private String transform;

    @Column(name = "constant_value")
    private String constantValue;
}
