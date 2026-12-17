package com.ss.corp.map.recommendation.exception;

/** 400: the request can't be processed as sent. */
public class BadRequestException extends RuntimeException {

    public BadRequestException(String message) {
        super(message);
    }
}
