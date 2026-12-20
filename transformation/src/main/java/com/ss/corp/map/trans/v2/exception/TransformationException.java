package com.ss.corp.map.trans.v2.exception;

import lombok.Getter;

/** Every failure V2 raises on purpose. The type says why, and decides the HTTP status and the error row. */
@Getter
public class TransformationException extends RuntimeException {

    public enum Type {
        /** Bad or missing configuration. */
        CONFIG,
        /** The same job is already running. */
        ALREADY_RUNNING,
        /** The source is empty or too small, so the target was left as it was. */
        FEED_INCOMPLETE,
        /** The load would drop more rows than max_drop_percent allows. */
        VOLUME_CHANGE
    }

    private final Type type;

    public TransformationException(Type type, String message) {
        super(message);
        this.type = type;
    }

    /** Shortcut for a CONFIG failure. */
    public static TransformationException config(String message) {
        return new TransformationException(Type.CONFIG, message);
    }
}
