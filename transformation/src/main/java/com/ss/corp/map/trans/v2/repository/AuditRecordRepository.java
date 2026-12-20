package com.ss.corp.map.trans.v2.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.ss.corp.map.trans.v2.entity.AuditRecord;

/** Writes and reads transformation_audit. */
public interface AuditRecordRepository extends JpaRepository<AuditRecord, String> {

    /** The most recent run of a job. */
    Optional<AuditRecord> findFirstByJobCodeOrderByStartedOnDesc(String jobCode);

    /** The last 20 runs of a job, newest first. */
    List<AuditRecord> findTop20ByJobCodeOrderByStartedOnDesc(String jobCode);
}
