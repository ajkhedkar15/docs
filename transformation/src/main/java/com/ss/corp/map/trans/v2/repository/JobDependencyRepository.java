package com.ss.corp.map.trans.v2.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.ss.corp.map.trans.v2.entity.JobDependency;

/** Reads transformation_dependency. */
public interface JobDependencyRepository extends JpaRepository<JobDependency, JobDependency.Key> {

    /** The jobs this job depends on. */
    List<JobDependency> findByJobCode(String jobCode);
}
