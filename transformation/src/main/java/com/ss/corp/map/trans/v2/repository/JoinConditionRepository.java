package com.ss.corp.map.trans.v2.repository;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.ss.corp.map.trans.v2.entity.JoinCondition;

/** Reads transformation_join_condition. */
public interface JoinConditionRepository extends JpaRepository<JoinCondition, Long> {

    /** The conditions of these joins, by join then id. */
    List<JoinCondition> findByJoinIdInOrderByJoinIdAscIdAsc(Collection<Long> joinIds);
}
