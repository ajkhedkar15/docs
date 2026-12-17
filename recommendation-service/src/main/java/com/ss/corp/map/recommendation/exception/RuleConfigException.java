package com.ss.corp.map.recommendation.exception;

/** 500: a row in recommendation_rule_config is not usable (bad table or column name). */
public class RuleConfigException extends RuntimeException {

    public RuleConfigException(String message) {
        super(message);
    }
}
