package com.ss.corp.map.trans.v2.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.ss.corp.map.trans.v2.entity.ColumnConfig;

/** Reads transformation_column_config. */
public interface ColumnConfigRepository extends JpaRepository<ColumnConfig, Long> {

    /** The column mappings of a job, in id order. */
    List<ColumnConfig> findByJobCodeOrderById(String jobCode);
}
