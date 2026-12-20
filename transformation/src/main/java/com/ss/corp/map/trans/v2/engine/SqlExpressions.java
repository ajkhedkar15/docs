package com.ss.corp.map.trans.v2.engine;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.ss.corp.map.trans.v2.entity.FilterConfig;
import com.ss.corp.map.trans.v2.entity.Tables;
import com.ss.corp.map.trans.v2.exception.TransformationException;

/**
 * SQL snippets for a single column: transforms, filters, join normalization and the "key is not blank" check.
 * {@code column} is always a column reference such as {@code s."le__company_status"}.
 */
final class SqlExpressions {

    enum Transform { DIRECT, TRIM, NULLIF_EMPTY, UPPER, LOWER, REMOVE_COMMAS, YES_NO, CONSTANT, NOT_BLANK, SPLIT_ARRAY, FALLBACK, EVIDENCE }

    enum FilterOp { EQ, NE, LIKE, IN, NOT_IN, IS_NULL, IS_NOT_NULL, IS_BLANK, IS_NOT_BLANK }

    /**
     * How a join condition compares its two columns. LIST and NAME_LIST read each side as a list
     * ("a, b; c" or a single value) and match when the two lists share a value.
     */
    enum Normalize {
        NONE, TRIM, TRIM_UPPER, TRIM_LOWER, TEXT, LIST, NAME_LIST;

        /** True for LIST and NAME_LIST: both sides are split into values before they are compared. */
        boolean isList() {
            return this == LIST || this == NAME_LIST;
        }
    }

    private SqlExpressions() {
    }

    /**
     * column_config.transform applied to a column. CONSTANT (a bound parameter) and FALLBACK (needs a second
     * column, see {@link #fallback}) are not handled here.
     */
    static String transform(String column, Transform transform) {
        String text = column + "::text";
        return switch (transform) {
            case DIRECT -> column;
            case TRIM -> "TRIM(" + text + ")";
            case NULLIF_EMPTY -> "NULLIF(TRIM(" + text + "), '')";
            case UPPER -> "UPPER(TRIM(" + text + "))";
            case LOWER -> "LOWER(TRIM(" + text + "))";
            case REMOVE_COMMAS -> "REPLACE(TRIM(" + text + "), ',', '')";
            case YES_NO -> "CASE WHEN UPPER(TRIM(" + text + ")) = 'YES' THEN 'Yes' ELSE 'No' END";
            case NOT_BLANK -> "(NULLIF(TRIM(" + text + "), '') IS NOT NULL)";
            case SPLIT_ARRAY -> "ARRAY(SELECT TRIM(part) FROM unnest(string_to_array(" + text + ", ',')) AS part"
                    + " WHERE NULLIF(TRIM(part), '') IS NOT NULL)";
            case CONSTANT -> throw new IllegalStateException("CONSTANT is a bound parameter");
            case FALLBACK -> throw new IllegalStateException("FALLBACK needs a second column: use fallback()");
            case EVIDENCE -> throw new IllegalStateException("EVIDENCE is an aggregate: use evidence()");
        };
    }

    /**
     * EVIDENCE: the JSON from constant_value plus "count" = how many distinct values of the column
     * (e.g. employee ids) are behind the row. Only valid when the rows are grouped by the business key.
     */
    static String evidence(String param, String column) {
        return "(CAST(:" + param + " AS jsonb) || jsonb_build_object('count', COUNT(DISTINCT " + column + "::text)))";
    }

    /** FALLBACK: the trimmed column, or the trimmed fallback column when the first one is blank. */
    static String fallback(String column, String fallbackColumn) {
        return "COALESCE(NULLIF(TRIM(" + column + "::text), ''), NULLIF(TRIM(" + fallbackColumn + "::text), ''))";
    }

    /** True when a business key value is present. Rows failing this are rejected and reported. */
    static String notBlank(String column, Transform transform) {
        String text = column + "::text";
        return switch (transform) {
            case CONSTANT -> "TRUE";
            case REMOVE_COMMAS -> "NULLIF(REPLACE(TRIM(" + text + "), ',', ''), '') IS NOT NULL";
            default -> "NULLIF(TRIM(" + text + "), '') IS NOT NULL";
        };
    }

    /** One side of a join condition, normalized so both sides compare the same way. */
    static String normalize(String column, Normalize normalize) {
        return switch (normalize) {
            case NONE -> column;
            case TRIM, TEXT -> "TRIM(" + column + "::text)";
            case TRIM_UPPER -> "UPPER(TRIM(" + column + "::text))";
            case TRIM_LOWER -> "LOWER(TRIM(" + column + "::text))";
            case LIST, NAME_LIST -> throw new IllegalStateException(normalize + " is matched with listValues()");
        };
    }

    /**
     * LIST / NAME_LIST: one row per value of the given columns, e.g.
     * {@code unnest("aur_transformation"."split_list"(concat_ws(',', t."a", t."b")))}.
     * The DB functions trim, upper-case and de-duplicate the values; name_list_keys also turns
     * "John A. Smith" into "JOHN SMITH" so names match on first + last name.
     */
    static String listValues(List<String> columns, Normalize normalize) {
        String function = normalize == Normalize.NAME_LIST ? Tables.NAME_LIST_FUNCTION : Tables.SPLIT_LIST_FUNCTION;
        List<String> texts = columns.stream().map(column -> column + "::text").toList();
        return "unnest(" + Sql.table(Tables.SCHEMA, function) + "(concat_ws(',', " + String.join(", ", texts) + ")))";
    }

    /** One filter_config row as a WHERE predicate. Filter values are bound into {@code params}, never inlined. */
    static String filter(String column, FilterConfig filter, Map<String, Object> params) {
        FilterOp op = parse(FilterOp.class, filter.getOperator(), "filter operator");
        boolean ignoreCase = filter.isCaseInsensitive();
        String text = ignoreCase ? "UPPER(TRIM(" + column + "::text))" : "TRIM(" + column + "::text)";
        String param = "f" + params.size() + "_" + filter.getSourceColumn();
        List<String> values = filterValues(filter, ignoreCase);
        return switch (op) {
            case EQ -> bind(params, param, values.getFirst(), text + " = :" + param);
            case NE -> bind(params, param, values.getFirst(), text + " IS DISTINCT FROM :" + param);
            case LIKE -> bind(params, param, values.getFirst(), text + " LIKE :" + param);
            case IN -> bind(params, param, values, text + " IN (:" + param + ")");
            case NOT_IN -> bind(params, param, values, "(" + column + " IS NULL OR " + text + " NOT IN (:" + param + "))");
            case IS_NULL -> column + " IS NULL";
            case IS_NOT_NULL -> column + " IS NOT NULL";
            case IS_BLANK -> "NULLIF(TRIM(" + column + "::text), '') IS NULL";
            case IS_NOT_BLANK -> "NULLIF(TRIM(" + column + "::text), '') IS NOT NULL";
        };
    }

    /** Reads an enum value from config, with a clear message when it is unknown. */
    static <E extends Enum<E>> E parse(Class<E> type, String value, String what) {
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException | NullPointerException e) {
            throw TransformationException.config("Unsupported " + what + ": " + value);
        }
    }

    /** Filter values trimmed, and upper-cased for case-insensitive filters. */
    private static List<String> filterValues(FilterConfig filter, boolean ignoreCase) {
        if (filter.getFilterValues() == null) {
            return List.of();
        }
        return Arrays.stream(filter.getFilterValues())
                .map(value -> ignoreCase ? value.trim().toUpperCase(Locale.ROOT) : value.trim())
                .toList();
    }

    /** Stores a parameter value and returns the condition that uses it. */
    private static String bind(Map<String, Object> params, String name, Object value, String condition) {
        params.put(name, value);
        return condition;
    }
}
