package com.ss.corp.map.trans.v2.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.ss.corp.map.trans.v2.entity.JobConfig;

/** Reads transformation_job_config. */
public interface JobConfigRepository extends JpaRepository<JobConfig, String> {

    /** Enabled jobs of one type (MASTER or MAPPING), sorted by code. */
    List<JobConfig> findByJobTypeAndEnabledTrueOrderByJobCode(String jobType);

    /** Every enabled job, sorted by code. */
    List<JobConfig> findByEnabledTrueOrderByJobCode();
}
