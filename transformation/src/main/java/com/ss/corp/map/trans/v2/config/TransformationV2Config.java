package com.ss.corp.map.trans.v2.config;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Beans V2 needs. */
@Configuration
public class TransformationV2Config {

    /**
     * Runs transformation jobs in the background, one at a time, so a request returns at once
     * and jobs never compete with each other for the same tables.
     */
    @Bean(destroyMethod = "shutdown")
    public ExecutorService transformationV2Executor() {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "transformation-v2");
            thread.setDaemon(true);
            return thread;
        });
    }
}
