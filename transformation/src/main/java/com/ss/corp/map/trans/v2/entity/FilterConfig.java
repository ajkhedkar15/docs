package com.ss.corp.map.trans.v2.entity;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/** One row of transformation_filter_config: a WHERE condition on one source column. */
@Getter
@Setter
@Entity
@Table(name = "transformation_filter_config", schema = Tables.SCHEMA)
public class FilterConfig {

    @Id
    @Column(name = "id")
    private Long id;

    @Column(name = "job_code")
    private String jobCode;

    @Column(name = "source_alias")
    private String sourceAlias;

    @Column(name = "source_column")
    private String sourceColumn;

    /** EQ, NE, LIKE, IN, NOT_IN, IS_NULL, IS_NOT_NULL, IS_BLANK, IS_NOT_BLANK. */
    @Column(name = "operator")
    private String operator;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "filter_values", columnDefinition = "text[]")
    private String[] filterValues;

    @Column(name = "case_insensitive")
    private boolean caseInsensitive;
}
