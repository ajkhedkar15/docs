package com.ss.corp.map.trans.v2.engine;

import java.util.Map;

/** SQL text plus its bound parameter values. */
public record SqlStatement(String sql, Map<String, Object> params) {
}
