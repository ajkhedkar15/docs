package com.ss.corp.map.trans.v2.engine;

import java.util.regex.Pattern;

import com.ss.corp.map.trans.v2.exception.TransformationException;

/** Tiny helpers for writing SQL text safely. */
public final class Sql {

    /** PostgreSQL names: letters (any case, e.g. "locationId"), digits, underscore, max 63 characters. */
    private static final Pattern VALID_NAME = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,62}$");

    private Sql() {
    }

    /** Double-quotes a schema, table or column name from config. Anything else is refused (no SQL injection). */
    public static String quote(String name) {
        if (name == null || !VALID_NAME.matcher(name).matches()) {
            throw TransformationException.config("Invalid SQL name: '" + name + "'");
        }
        return "\"" + name + "\"";
    }

    /** "schema"."table" */
    public static String table(String schema, String table) {
        return quote(schema) + "." + quote(table);
    }

    /** Replaces each {name} in the template with its value. Arguments are name, value, name, value, ... */
    public static String fill(String template, String... namesAndValues) {
        String sql = template;
        for (int i = 0; i < namesAndValues.length; i += 2) {
            sql = sql.replace("{" + namesAndValues[i] + "}", namesAndValues[i + 1]);
        }
        return sql;
    }
}
