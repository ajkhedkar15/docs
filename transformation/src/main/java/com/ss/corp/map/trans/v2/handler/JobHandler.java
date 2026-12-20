package com.ss.corp.map.trans.v2.handler;

import com.ss.corp.map.trans.v2.model.JobDefinition;

/**
 * An optional extra step for a job whose rules can't be written as config. It runs after the SQL load,
 * in the same transaction, so its changes commit or roll back together with the load.
 * A job uses a handler when transformation_job_config.handler_key equals {@link #key()}.
 */
public interface JobHandler {

    /** The handler_key this handler serves, e.g. "le_parent_child". */
    String key();

    /**
     * Does the extra work. Use NamedParameterJdbcTemplate so the work joins the load's transaction.
     *
     * @return a one-line summary for the run's warnings, plus any rows to record in transformation_error
     */
    HandlerResult afterLoad(JobDefinition definition, String tranId);
}
