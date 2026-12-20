package com.ss.corp.map.trans.v2.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/** One row of transformation_join_condition: left_column = right_column, both sides normalized. */
@Getter
@Setter
@Entity
@Table(name = "transformation_join_condition", schema = Tables.SCHEMA)
public class JoinCondition {

    @Id
    @Column(name = "id")
    private Long id;

    @Column(name = "join_id")
    private Long joinId;

    @Column(name = "left_column")
    private String leftColumn;

    @Column(name = "right_column")
    private String rightColumn;

    /** NONE, TRIM, TRIM_UPPER, TRIM_LOWER, TEXT or LIST. */
    @Column(name = "normalize")
    private String normalize;

    /**
     * LIST only: what the left column holds. VALUE (default), EMPLOYEE_ID, EMAIL, FIRST_LAST ("John Smith"),
     * LAST_FIRST ("Smith, John"), FIRST_ONLY or LAST_ONLY.
     */
    @Column(name = "left_format")
    private String leftFormat;

    /** LIST only: what the right column holds (same values as left_format). */
    @Column(name = "right_format")
    private String rightFormat;
}
