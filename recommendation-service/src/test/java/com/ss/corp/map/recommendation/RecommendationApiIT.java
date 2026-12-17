package com.ss.corp.map.recommendation;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * Runs the whole service against PostgreSQL with the Legal Entity mapping as specified in the workbook.
 * Each test runs in a transaction that is rolled back, data included (test-data.sql).
 */
@SpringBootTest(properties = {
    "spring.datasource.url=${TEST_DB_URL:jdbc:postgresql://localhost:5432/map_test}",
    "spring.datasource.username=${TEST_DB_USERNAME:postgres}",
    "spring.datasource.password=${TEST_DB_PASSWORD:postgres}"
})
@AutoConfigureMockMvc
@Transactional
@Sql("/test-data.sql")
class RecommendationApiIT {

    private static final String PREVIEW = """
            {
              "aeId": "AE1001", "aeInternalId": "INT1001", "mode": "PREVIEW",
              "attributes": {
                "EST": [ { "id": "10001", "name": "Custody Operations" }, { "id": "10002", "name": "Fund Accounting" } ],
                "LEGAL_ENTITY": [ { "id": "2004", "name": "Tagged Entity" } ]
              }
            }""";

    private static final String PERSIST = """
            { "aeId": "AE1001", "aeInternalId": "INT1001", "mode": "PERSIST" }""";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void generate_preview_returnsDetailedAndGenericReasonsFromEvidence() throws Exception {
        generate(PREVIEW)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("PREVIEW"))
                .andExpect(jsonPath("$.totalCount").value(5))
                // Model: varchar business_function_id, detailed text from ownerCount
                .andExpect(jsonPath("$.recommendations.MODEL[0].reason.text").value(
                        "This Model is recommended because 2 of its registered Model Owners belong to an Enterprise "
                                + "Service Taxonomy (EST) business function associated with this Auditable Entity."))
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[*].id").value(contains("2001", "2002", "2005")))
                // Application: keyed on business_function_id (the EST id), with role evidence
                .andExpect(jsonPath("$.recommendations.APPLICATION[0].id").value("APP123"))
                .andExpect(jsonPath("$.recommendations.APPLICATION[0].name").value("Custody Processing Application"))
                .andExpect(jsonPath("$.recommendations.APPLICATION[0].reason.reasonType").value("DETAILED"))
                .andExpect(jsonPath("$.recommendations.APPLICATION[0].reason.text").value(
                        "This Application is recommended because its Business SME and/or Authorizing SVP belongs to "
                                + "an EST Business Function associated with this Auditable Entity."))
                .andExpect(jsonPath("$.recommendations.APPLICATION[0].reason.evidence.relationships[*].role")
                        .value(contains("BUSINESS_SME", "AUTHORIZING_SVP")))
                // Two ESTs point to 2001: driver ids listed, employee counts added, employees joined
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[0].status").doesNotExist())
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[0].reason.reasonType").value("DETAILED"))
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[0].reason.text").value(
                        "This Legal Entity is recommended because 5 active employees belonging to an EST business "
                                + "function associated with this Auditable Entity are registered under this Legal Entity."))
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[0].reason.ruleCode").value("EST_LE_EMPLOYEE_MAPPING"))
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[0].reason.relationshipPath")
                        .value("EST -> Employee -> Legal Entity"))
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[0].reason.evidence.estIds").value(contains("10001", "10002")))
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[0].reason.evidence.estId").doesNotExist())
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[0].reason.evidence.employeeCount").value(5))
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[0].reason.evidence.employees", hasSize(3)))
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[0].reason.evidence.source")
                        .value("archer_or_employee_mapping_g"))
                // One EST: that row's evidence as stored
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[1].reason.evidence.estId").value("10001"))
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[1].reason.evidence.employeeCount").value(1))
                // No evidence JSON: generic reason
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[2].reason.reasonType").value("GENERIC"))
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[2].reason.text").value(
                        "This Legal Entity is recommended because it is associated with an EST currently tagged to "
                                + "this Auditable Entity."));

        Integer stored = jdbc.queryForObject("select count(*) from aur_map_app.ae_attribute_recommendation", Integer.class);
        org.assertj.core.api.Assertions.assertThat(stored).isZero();
    }

    @Test
    void generate_persist_keepsReviewDecisionsAndSupersedesObsolete() throws Exception {
        insertStored("2002", "REJECTED");
        insertStored("2009", "PENDING");

        generate(PERSIST).andExpect(status().isOk());
        generate(PERSIST) // a second run changes nothing
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("PERSIST"))
                .andExpect(jsonPath("$.totalCount").value(4))
                .andExpect(jsonPath("$.recommendations.APPLICATION[*].id").value(contains("APP123")))
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[*].id").value(contains("2001", "2005")))
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[*].status").value(contains("PENDING", "PENDING")))
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[0].reason.evidence.employeeCount").value(5));

        org.assertj.core.api.Assertions.assertThat(statusOf("2002")).isEqualTo("REJECTED");
        org.assertj.core.api.Assertions.assertThat(statusOf("2009")).isEqualTo("SUPERSEDED");

        mvc.perform(get("/api/v1/recommendations/aes/AE1001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("STORED"))
                .andExpect(jsonPath("$.aeInternalId").value("INT1001"))
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[*].id").value(contains("2001", "2005")))
                .andExpect(jsonPath("$.recommendations.LEGAL_ENTITY[0].reason.reasonType").value("DETAILED"));
    }

    @Test
    void generate_unknownAttributeType_returns400() throws Exception {
        generate(PREVIEW.replace("\"LEGAL_ENTITY\"", "\"LEGAL_ENTITIES\""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Unknown attribute type: LEGAL_ENTITIES"));
    }

    @Test
    void generate_persistUnknownAe_returns404() throws Exception {
        generate(PERSIST.replace("AE1001", "AE9999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("AE not found: AE9999"))
                .andExpect(jsonPath("$.errors").doesNotExist());
    }

    private ResultActions generate(String body) throws Exception {
        return mvc.perform(post("/api/v1/recommendations/generate")
                .header("X-User-Id", "u123")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private void insertStored(String leCode, String status) {
        jdbc.update("""
                insert into aur_map_app.ae_attribute_recommendation
                (id, ae_id, attr_type, attr_id, attr_name, status, rule_code, reason_type, reason_text,
                 created_on, created_by, modified_on, modified_by)
                values (gen_random_uuid(), 'AE1001', 'LEGAL_ENTITY', ?, 'x', ?, 'EST_LE_EMPLOYEE_MAPPING', 'GENERIC',
                        'x', now(), 'seed', now(), 'seed')""", leCode, status);
    }

    private String statusOf(String leCode) {
        return jdbc.queryForObject(
                "select status from aur_map_app.ae_attribute_recommendation where ae_id = 'AE1001' and attr_id = ?",
                String.class, leCode);
    }
}
