package com.ss.corp.map.recommendation.exception;

/** 404: the AE doesn't exist. */
public class NotFoundException extends RuntimeException {

    public NotFoundException(String message) {
        super(message);
    }
}
