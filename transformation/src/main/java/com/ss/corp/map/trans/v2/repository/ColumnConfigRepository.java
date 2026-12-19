package com.ss.corp.map.trans.v2.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.ss.corp.map.trans.v2.entity.ColumnConfig;

public interface ColumnConfigRepository extends JpaRepository<ColumnConfig, Long> {

    List<ColumnConfig> findByJobCodeOrderById(String jobCode);
}
