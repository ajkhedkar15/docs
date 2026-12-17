package com.ss.corp.map.recommendation.repository;

import com.ss.corp.map.recommendation.engine.RecommendationCandidate;
import com.ss.corp.map.recommendation.entity.RecommendationRuleConfig;
import com.ss.corp.map.recommendation.exception.RuleConfigException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Runs one rule: reads the active rows of its mapping table for the driver ids and joins the target's master so that only
 * active targets come back, with their names. Every rule uses this same query, built from its config row.
 *
 * <p>The driver column is compared as text, so text and bigint ids (est_id) both work.
 *
 * <p>Table and column names come from recommendation_rule_config (never from a request) and are checked
 * against a strict pattern before use. The driver ids are bound as parameters.
 */
@Repository
@RequiredArgsConstructor
public class GenericMappingExecutor {

    private static final Pattern COLUMN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,62}");
    private static final Pattern TABLE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,62}(\\.[A-Za-z_][A-Za-z0-9_]{0,62})?");

    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public List<RecommendationCandidate> findCandidates(RecommendationRuleConfig rule, Collection<String> driverIds) {
        if (driverIds.isEmpty()) {
            return List.of();
        }
        return jdbc.query(buildSql(rule), Map.of("driverIds", driverIds), (rs, i) -> new RecommendationCandidate(
                rule.getTargetAttrType(),
                rs.getString("target_id"),
                rs.getString("target_name"),
                rule.getRuleCode(),
                rule.getDriverAttrType(),
                rs.getString("driver_id"),
                readEvidence(rule, rs.getString("evidence"))));
    }

    String buildSql(RecommendationRuleConfig rule) {
        String evidence = rule.getEvidenceColumn() == null
                ? "null"
                : "m." + column(rule, rule.getEvidenceColumn()) + "::text";
        String activeMapping = rule.getMappingActiveColumn() == null
                ? ""
                : " and m." + column(rule, rule.getMappingActiveColumn()) + " = true";
        String activeMaster = rule.getMasterActiveColumn() == null
                ? ""
                : " and ms." + column(rule, rule.getMasterActiveColumn()) + " = true";
        return "select m." + column(rule, rule.getTargetColumn()) + " as target_id,"
                + " m." + column(rule, rule.getDriverColumn()) + " as driver_id,"
                + " ms." + column(rule, rule.getMasterNameColumn()) + " as target_name,"
                + " " + evidence + " as evidence"
                + " from " + table(rule, rule.getMappingSource()) + " m"
                + " join " + table(rule, rule.getMasterSource()) + " ms"
                + " on ms." + column(rule, rule.getMasterIdColumn()) + " = m." + column(rule, rule.getTargetColumn())
                + " where cast(m." + column(rule, rule.getDriverColumn()) + " as text) in (:driverIds)"
                + activeMapping
                + activeMaster
                + " order by driver_id, target_id";
    }

    private JsonNode readEvidence(RecommendationRuleConfig rule, String json) {
        if (json == null) {
            return NullNode.getInstance();
        }
        try {
            return objectMapper.readTree(json);
        } catch (JsonProcessingException e) {
            throw new RuleConfigException("Rule " + rule.getRuleCode() + ": evidence is not valid JSON");
        }
    }

    private static String column(RecommendationRuleConfig rule, String name) {
        return checked(rule, name, COLUMN);
    }

    private static String table(RecommendationRuleConfig rule, String name) {
        return checked(rule, name, TABLE);
    }

    private static String checked(RecommendationRuleConfig rule, String name, Pattern pattern) {
        if (name == null || !pattern.matcher(name).matches()) {
            throw new RuleConfigException("Rule " + rule.getRuleCode() + ": invalid table or column name '" + name + "'");
        }
        return name;
    }
}
