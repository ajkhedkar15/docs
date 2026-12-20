package com.ss.corp.map.trans.v2.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.ss.corp.map.trans.v2.entity.FilterConfig;

/** Reads transformation_filter_config. */
public interface FilterConfigRepository extends JpaRepository<FilterConfig, Long> {

    /** The filters of a job, in id order. */
    List<FilterConfig> findByJobCodeOrderById(String jobCode);
}
