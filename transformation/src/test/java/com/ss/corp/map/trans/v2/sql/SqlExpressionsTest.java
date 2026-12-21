package com.ss.corp.map.trans.v2.sql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.ss.corp.map.trans.v2.TestJobs;
import com.ss.corp.map.trans.v2.exception.TransformationException;
import com.ss.corp.map.trans.v2.sql.SqlExpressions.FilterOp;
import com.ss.corp.map.trans.v2.sql.SqlExpressions.MatchFormat;
import com.ss.corp.map.trans.v2.sql.SqlExpressions.Normalize;
import com.ss.corp.map.trans.v2.sql.SqlExpressions.Transform;

/** The small SQL pieces each config value turns into. No database needed. */
class SqlExpressionsTest {

    @Test
    void columnTransforms() {
        assertThat(SqlExpressions.transform("c", Transform.DIRECT)).isEqualTo("c");
        assertThat(SqlExpressions.transform("c", Transform.TRIM)).isEqualTo("TRIM(c::text)");
        assertThat(SqlExpressions.transform("c", Transform.NULLIF_EMPTY)).isEqualTo("NULLIF(TRIM(c::text), '')");
        assertThat(SqlExpressions.transform("c", Transform.UPPER)).isEqualTo("UPPER(TRIM(c::text))");
        assertThat(SqlExpressions.transform("c", Transform.LOWER)).isEqualTo("LOWER(TRIM(c::text))");
        assertThat(SqlExpressions.transform("c", Transform.REMOVE_COMMAS)).isEqualTo("REPLACE(TRIM(c::text), ',', '')");
        assertThat(SqlExpressions.transform("c", Transform.YES_NO)).contains("= 'YES' THEN 'Yes' ELSE 'No'");
        assertThat(SqlExpressions.transform("c", Transform.NOT_BLANK)).isEqualTo("(NULLIF(TRIM(c::text), '') IS NOT NULL)");
        assertThat(SqlExpressions.transform("c", Transform.SPLIT_ARRAY)).startsWith("ARRAY(SELECT TRIM(part)");
    }

    @Test
    void transformsThatNeedMoreThanOneColumnAreNotBuiltHere() {
        assertThatThrownBy(() -> SqlExpressions.transform("c", Transform.CONSTANT)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> SqlExpressions.transform("c", Transform.FALLBACK)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> SqlExpressions.transform("c", Transform.EVIDENCE)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void evidenceAddsTheDistinctCountToTheConfiguredJson() {
        assertThat(SqlExpressions.evidence("c_evidence", "s.emp"))
                .isEqualTo("(CAST(:c_evidence AS jsonb) || jsonb_build_object('count', COUNT(DISTINCT s.emp::text)))");
    }

    @Test
    void blankKeyCheckDependsOnTheTransform() {
        assertThat(SqlExpressions.notBlank("c", Transform.CONSTANT)).isEqualTo("TRUE");
        assertThat(SqlExpressions.notBlank("c", Transform.REMOVE_COMMAS)).contains("REPLACE(");
        assertThat(SqlExpressions.notBlank("c", Transform.TRIM)).isEqualTo("NULLIF(TRIM(c::text), '') IS NOT NULL");
    }

    @Test
    void joinNormalizeOptions() {
        assertThat(SqlExpressions.normalize("c", Normalize.NONE)).isEqualTo("c");
        assertThat(SqlExpressions.normalize("c", Normalize.TRIM)).isEqualTo("TRIM(c::text)");
        assertThat(SqlExpressions.normalize("c", Normalize.TEXT)).isEqualTo("TRIM(c::text)");
        assertThat(SqlExpressions.normalize("c", Normalize.TRIM_UPPER)).isEqualTo("UPPER(TRIM(c::text))");
        assertThat(SqlExpressions.normalize("c", Normalize.TRIM_LOWER)).isEqualTo("LOWER(TRIM(c::text))");
        assertThatThrownBy(() -> SqlExpressions.normalize("c", Normalize.LIST)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void listValuesCallMatchKeysWithEveryColumnOfTheSide() {
        assertThat(SqlExpressions.listValues(List.of("t.\"sme\"", "t.\"svp\""), MatchFormat.EMPLOYEE_ID, "FULL"))
                .isEqualTo("unnest(\"aur_transformation\".\"match_keys\"(concat_ws(';', t.\"sme\"::text, t.\"svp\"::text),"
                        + " 'EMPLOYEE_ID', 'FULL'))");
    }

    @Test
    void namesAreComparedOnWhatBothSidesHave() {
        assertThat(MatchFormat.matchOn(MatchFormat.FIRST_ONLY, MatchFormat.FIRST_LAST)).isEqualTo("FIRST");
        assertThat(MatchFormat.matchOn(MatchFormat.LAST_FIRST, MatchFormat.LAST_ONLY)).isEqualTo("LAST");
        assertThat(MatchFormat.matchOn(MatchFormat.LAST_FIRST, MatchFormat.FIRST_LAST)).isEqualTo("FULL");
        assertThat(MatchFormat.matchOn(MatchFormat.EMPLOYEE_ID, MatchFormat.EMPLOYEE_ID)).isEqualTo("FULL");
    }

    @Test
    void blankFormatMeansValueAndUnknownFormatIsAConfigError() {
        assertThat(SqlExpressions.format(null)).isEqualTo(MatchFormat.VALUE);
        assertThat(SqlExpressions.format(" ")).isEqualTo(MatchFormat.VALUE);
        assertThat(SqlExpressions.format("first_last")).isEqualTo(MatchFormat.FIRST_LAST);
        assertThatThrownBy(() -> SqlExpressions.format("NICKNAME"))
                .isInstanceOf(TransformationException.class).hasMessageContaining("Unsupported match format: NICKNAME");
    }

    @Test
    void filtersBindTheirValuesAndNeverInlineThem() {
        Map<String, Object> params = new HashMap<>();
        String in = SqlExpressions.filter("s.c", TestJobs.filter("A", "status", "IN", true, " a ", "b"), params);
        assertThat(in).isEqualTo("UPPER(TRIM(s.c::text)) IN (:f0_status)");
        assertThat(params).containsEntry("f0_status", List.of("A", "B"));

        String eq = SqlExpressions.filter("s.c", TestJobs.filter("A", "code", "EQ", false, "Ab"), params);
        assertThat(eq).isEqualTo("TRIM(s.c::text) = :f1_code");
        assertThat(params).containsEntry("f1_code", "Ab");
    }

    @Test
    void everyFilterOperator() {
        Map<String, Object> params = new HashMap<>();
        assertThat(filter(FilterOp.NE, params)).contains("IS DISTINCT FROM :");
        assertThat(filter(FilterOp.LIKE, params)).contains("LIKE :");
        assertThat(filter(FilterOp.NOT_IN, params)).startsWith("(s.c IS NULL OR ").contains("NOT IN (:");
        assertThat(filter(FilterOp.IS_NULL, params)).isEqualTo("s.c IS NULL");
        assertThat(filter(FilterOp.IS_NOT_NULL, params)).isEqualTo("s.c IS NOT NULL");
        assertThat(filter(FilterOp.IS_BLANK, params)).isEqualTo("NULLIF(TRIM(s.c::text), '') IS NULL");
        assertThat(filter(FilterOp.IS_NOT_BLANK, params)).isEqualTo("NULLIF(TRIM(s.c::text), '') IS NOT NULL");
    }

    @Test
    void unknownOperatorIsAConfigError() {
        assertThatThrownBy(() -> SqlExpressions.filter("s.c", TestJobs.filter("A", "c", "BETWEEN", true, "1"),
                new HashMap<>())).isInstanceOf(TransformationException.class).hasMessageContaining("filter operator");
    }

    private static String filter(FilterOp op, Map<String, Object> params) {
        return SqlExpressions.filter("s.c", TestJobs.filter("A", "c", op.name(), true, "x"), params);
    }
}
