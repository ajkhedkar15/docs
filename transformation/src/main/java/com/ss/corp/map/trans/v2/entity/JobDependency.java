package com.ss.corp.map.trans.v2.entity;

import java.io.Serializable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;

/** One row of transformation_dependency: job_code runs only after depends_on_job_code succeeded. */
@Getter
@Setter
@Entity
@IdClass(JobDependency.Key.class)
@Table(name = "transformation_dependency", schema = Tables.SCHEMA)
public class JobDependency {

    @Id
    @Column(name = "job_code")
    private String jobCode;

    @Id
    @Column(name = "depends_on_job_code")
    private String dependsOnJobCode;

    /** Composite primary key. */
    @Getter
    @Setter
    @EqualsAndHashCode
    public static class Key implements Serializable {
        private String jobCode;
        private String dependsOnJobCode;
    }
}
