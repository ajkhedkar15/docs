package com.ss.corp.map.trans.v2.handler;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

/** Finds the {@link JobHandler} for a handler_key. Every JobHandler bean is registered automatically. */
@Component
public class JobHandlerRegistry {

    private final Map<String, JobHandler> handlers;

    public JobHandlerRegistry(List<JobHandler> handlers) {
        this.handlers = handlers.stream().collect(Collectors.toMap(JobHandler::key, Function.identity()));
    }

    /** The handler for this key, or empty when the key is blank or no handler is registered for it. */
    public Optional<JobHandler> find(String handlerKey) {
        if (handlerKey == null || handlerKey.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(handlers.get(handlerKey.trim()));
    }
}
