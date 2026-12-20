package com.ss.corp.map.trans.v2.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.ss.corp.map.trans.v2.entity.SourceConfig;

/** Reads transformation_source_config. */
public interface SourceConfigRepository extends JpaRepository<SourceConfig, Long> {

    /** The enabled sources of a job, in id order. */
    List<SourceConfig> findByJobCodeAndEnabledTrueOrderById(String jobCode);
}
