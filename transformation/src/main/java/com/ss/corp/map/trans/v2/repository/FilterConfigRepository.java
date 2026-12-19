package com.ss.corp.map.trans.v2.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.ss.corp.map.trans.v2.entity.FilterConfig;

public interface FilterConfigRepository extends JpaRepository<FilterConfig, Long> {

    List<FilterConfig> findByJobCodeOrderById(String jobCode);
}
