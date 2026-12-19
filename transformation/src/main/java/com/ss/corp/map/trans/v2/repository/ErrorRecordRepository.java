package com.ss.corp.map.trans.v2.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.ss.corp.map.trans.v2.entity.ErrorRecord;

public interface ErrorRecordRepository extends JpaRepository<ErrorRecord, Long> {

    List<ErrorRecord> findByTranIdOrderById(String tranId);
}
