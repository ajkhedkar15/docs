package com.ss.corp.map.trans.v2.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/** One row of transformation_join_config: right_alias is joined to left_alias. */
@Getter
@Setter
@Entity
@Table(name = "transformation_join_config", schema = Tables.SCHEMA)
public class JoinConfig {

    @Id
    @Column(name = "id")
    private Long id;

    @Column(name = "job_code")
    private String jobCode;

    /** Joins are applied in this order (1, 2, ...). */
    @Column(name = "join_ordinal")
    private Integer joinOrdinal;

    @Column(name = "left_alias")
    private String leftAlias;

    @Column(name = "right_alias")
    private String rightAlias;

    /** INNER or LEFT. */
    @Column(name = "join_type")
    private String joinType;
}
