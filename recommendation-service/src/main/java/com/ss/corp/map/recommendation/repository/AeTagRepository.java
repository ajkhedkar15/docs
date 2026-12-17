package com.ss.corp.map.recommendation.repository;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Reads the AE and its committed tags, which the main mAP API service owns. */
@Repository
@RequiredArgsConstructor
public class AeTagRepository {

    /** One active tag: attr_type is the main API's key (est, legalEntity, ...). */
    public record CommittedTag(String attrType, String attrId) {}

    private final JdbcTemplate jdbc;

    public boolean aeExists(String aeId) {
        Boolean exists = jdbc.queryForObject(
                "select exists (select 1 from aur_map_app.auditable_entity where ae_id = ?)", Boolean.class, aeId);
        return Boolean.TRUE.equals(exists);
    }

    public List<CommittedTag> findActiveTags(String aeId) {
        return jdbc.query(
                "select attr_type, attr_id from aur_map_app.auditable_entity_attributes where ae_id = ? and attr_status",
                (rs, i) -> new CommittedTag(rs.getString("attr_type"), rs.getString("attr_id")),
                aeId);
    }

    /** Serialises PERSIST runs for one AE until the transaction ends. */
    public void lockAe(String aeId) {
        jdbc.query("select pg_advisory_xact_lock(hashtext(?))", rs -> null, aeId);
    }
}
