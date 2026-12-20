package com.ss.corp.map.trans.v2.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.ss.corp.map.trans.v2.entity.JoinConfig;

/** Reads transformation_join_config. */
public interface JoinConfigRepository extends JpaRepository<JoinConfig, Long> {

    /** The joins of a job, in join order. */
    List<JoinConfig> findByJobCodeOrderByJoinOrdinal(String jobCode);
}
