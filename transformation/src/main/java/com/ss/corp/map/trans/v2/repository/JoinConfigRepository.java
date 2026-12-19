package com.ss.corp.map.trans.v2.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.ss.corp.map.trans.v2.entity.JoinConfig;

public interface JoinConfigRepository extends JpaRepository<JoinConfig, Long> {

    List<JoinConfig> findByJobCodeOrderByJoinOrdinal(String jobCode);
}
