package com.ss.corp.map.trans.v2.controller;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.ss.corp.map.trans.v2.exception.TransformationException;

/** Turns a {@link TransformationException} into a clear HTTP answer instead of a 500. Applies to V2 only. */
@RestControllerAdvice(assignableTypes = TransformationControllerV2.class)
public class TransformationExceptionHandlerV2 {

    /** CONFIG -> 400, ALREADY_RUNNING -> 409, safety-check failures (dry run) -> 422. */
    @ExceptionHandler(TransformationException.class)
    public ResponseEntity<Map<String, String>> handle(TransformationException e) {
        HttpStatus status = switch (e.getType()) {
            case CONFIG -> HttpStatus.BAD_REQUEST;
            case ALREADY_RUNNING -> HttpStatus.CONFLICT;
            case FEED_INCOMPLETE, VOLUME_CHANGE -> HttpStatus.UNPROCESSABLE_ENTITY;
        };
        return ResponseEntity.status(status).body(Map.of("type", e.getType().name(), "error", e.getMessage()));
    }
}
