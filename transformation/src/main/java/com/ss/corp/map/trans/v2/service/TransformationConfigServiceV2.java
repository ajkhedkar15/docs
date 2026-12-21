package com.ss.corp.map.trans.v2.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ss.corp.map.trans.v2.entity.JobConfig;
import com.ss.corp.map.trans.v2.entity.JobDependency;
import com.ss.corp.map.trans.v2.entity.JoinConfig;
import com.ss.corp.map.trans.v2.exception.TransformationException;
import com.ss.corp.map.trans.v2.model.JobDefinition;
import com.ss.corp.map.trans.v2.repository.ColumnConfigRepository;
import com.ss.corp.map.trans.v2.repository.FilterConfigRepository;
import com.ss.corp.map.trans.v2.repository.JobConfigRepository;
import com.ss.corp.map.trans.v2.repository.JobDependencyRepository;
import com.ss.corp.map.trans.v2.repository.JoinConditionRepository;
import com.ss.corp.map.trans.v2.repository.JoinConfigRepository;
import com.ss.corp.map.trans.v2.repository.SourceConfigRepository;

import lombok.RequiredArgsConstructor;

/** Reads job configuration from the transformation_* tables. Read-only; never changes config. */
@Service
@RequiredArgsConstructor
public class TransformationConfigServiceV2 {

    private final JobConfigRepository jobs;
    private final SourceConfigRepository sources;
    private final ColumnConfigRepository columns;
    private final FilterConfigRepository filters;
    private final JoinConfigRepository joins;
    private final JoinConditionRepository joinConditions;
    private final JobDependencyRepository dependencies;

    /** Jobs V2 must not run yet (they still need the old Java handlers). */
    @Value("${transformation.v2.excluded-jobs:}")
    private Set<String> excludedJobs;

    /** One job's config row. Fails when the job does not exist. */
    @Transactional(readOnly = true)
    public JobConfig getJob(String jobCode) {
        return jobs.findById(jobCode)
                .orElseThrow(() -> TransformationException.config("Job " + jobCode + " does not exist"));
    }

    /** Everything configured for one job: job row, sources, columns, filters, joins and join conditions. */
    @Transactional(readOnly = true)
    public JobDefinition loadDefinition(String jobCode) {
        // The job row (fails if the job does not exist)
        JobConfig job = getJob(jobCode);
        // Its joins in join_ordinal order, and their ids to read the join conditions
        List<JoinConfig> jobJoins = joins.findByJobCodeOrderByJoinOrdinal(jobCode);
        List<Long> joinIds = jobJoins.stream().map(JoinConfig::getId).toList();
        // Everything in one object: the engine builds all SQL from it
        return new JobDefinition(
                job,
                sources.findByJobCodeAndEnabledTrueOrderById(jobCode),
                columns.findByJobCodeOrderById(jobCode),
                filters.findByJobCodeOrderById(jobCode),
                jobJoins,
                joinIds.isEmpty() ? List.of() : joinConditions.findByJoinIdInOrderByJoinIdAscIdAsc(joinIds));
    }

    /** Enabled, non-excluded jobs of one type (MASTER, MAPPING), or of every type when jobType is ALL. */
    @Transactional(readOnly = true)
    public List<JobConfig> findRunnableJobs(String jobType) {
        List<JobConfig> found = "ALL".equalsIgnoreCase(jobType)
                ? jobs.findByEnabledTrueOrderByJobCode()
                : jobs.findByJobTypeAndEnabledTrueOrderByJobCode(jobType.toUpperCase());
        return found.stream().filter(job -> !excludedJobs.contains(job.getJobCode())).toList();
    }

    /** True when V2 is not allowed to run this job (see transformation.v2.excluded-jobs). */
    public boolean isExcluded(String jobCode) {
        return excludedJobs.contains(jobCode);
    }

    /** The job codes this job depends on (they must have succeeded first). */
    @Transactional(readOnly = true)
    public List<String> dependenciesOf(String jobCode) {
        return dependencies.findByJobCode(jobCode).stream().map(JobDependency::getDependsOnJobCode).toList();
    }

    /**
     * Sorts jobs so every job comes after the jobs it depends on (masters before the mappings that need them).
     * Within that, MASTER jobs come first, then by job code. Fails on a dependency cycle.
     */
    @Transactional(readOnly = true)
    public List<JobConfig> sortByDependencies(List<JobConfig> jobList) {
        // Jobs still to place, MASTER jobs first
        Map<String, JobConfig> pending = new LinkedHashMap<>();
        jobList.stream()
                .sorted((a, b) -> ("MASTER".equals(a.getJobType()) ? 0 : 1) - ("MASTER".equals(b.getJobType()) ? 0 : 1))
                .forEach(job -> pending.put(job.getJobCode(), job));
        List<JobConfig> ordered = new ArrayList<>();
        Set<String> placed = new LinkedHashSet<>();
        // Each round, place the first job whose dependencies are all placed (or not in this list)
        while (!pending.isEmpty()) {
            JobConfig next = pending.values().stream()
                    .filter(job -> dependenciesOf(job.getJobCode()).stream()
                            .allMatch(dep -> placed.contains(dep) || !pending.containsKey(dep)))
                    .findFirst()
                    .orElseThrow(() -> TransformationException.config("Dependency cycle among " + pending.keySet()));
            ordered.add(next);
            placed.add(next.getJobCode());
            pending.remove(next.getJobCode());
        }
        return ordered;
    }
}
