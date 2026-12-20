package com.ss.corp.map.trans.v2.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.ss.corp.map.trans.v2.entity.ErrorRecord;

/** Writes and reads transformation_error. */
public interface ErrorRecordRepository extends JpaRepository<ErrorRecord, Long> {

    /** The error rows of one run, in id order. */
    List<ErrorRecord> findByTranIdOrderById(String tranId);
}
