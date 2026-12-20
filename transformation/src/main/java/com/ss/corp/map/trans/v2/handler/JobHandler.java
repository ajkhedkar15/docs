package com.ss.corp.map.trans.v2.handler;

import com.ss.corp.map.trans.v2.model.JobDefinition;
import com.ss.corp.map.trans.v2.model.RunResult;

/**
 * An optional extra step for a job whose rules can't be written as config. It runs after the SQL load,
 * in the same transaction, so its changes commit or roll back together with the load.
 * A job uses a handler when transformation_job_config.handler_key equals {@link #key()}.
 */
public interface JobHandler {

    /** The handler_key this handler serves, e.g. "LE_PARENT_CHILD". */
    String key();

    /**
     * Does the extra work. Use the given JDBC template so the work joins the load's transaction.
     *
     * @return a one-line summary that goes into the run's warnings/log
     */
    String afterLoad(JobDefinition definition, String tranId, RunResult loadResult);
}
