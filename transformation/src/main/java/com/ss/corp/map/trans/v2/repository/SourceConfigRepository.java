package com.ss.corp.map.trans.v2.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.ss.corp.map.trans.v2.entity.SourceConfig;

public interface SourceConfigRepository extends JpaRepository<SourceConfig, Long> {

    List<SourceConfig> findByJobCodeAndEnabledTrueOrderById(String jobCode);
}
