package com.ss.corp.map.trans.v2.sql;

import com.ss.corp.map.trans.v2.entity.Tables;

/**
 * Every SQL statement of the AE attribute handler ({@code AeAttributeHandler}), in one place.
 * The handler only decides the order and runs them; this class only builds the SQL text.
 * Tags live in a temp table ({@link #TAGS}) for the length of one run.
 */
public final class AeAttributeSql {

    /** Temp table of the run's tags, dropped at commit or rollback. */
    public static final String TAGS = "\"ae_attribute_tags\"";

    /**
     * Step 1. {sourceRows} is the engine's WITH clause ending in {@code src}. One row per natural key.
     * metadata comes from the DB function ae_attribute_metadata (created by demo/07_ae_attribute_changes.sql).
     */
    private static final String BUILD_TAGS = """
            -- temp table, lives only for this run (dropped at commit or rollback)
            CREATE TEMP TABLE {tags} ON COMMIT DROP AS
            -- src = source rows after the job's filters and column config (built by the engine)
            {sourceRows}
            -- one tag per natural key (two raw types can map to the same mAP type)
            SELECT DISTINCT ON (src.ae_id, src.ae_internal_id, mapped.attr_type, src.source_attr_id,
                                COALESCE(meta.metadata ->> 'type', ''))
                row_number() OVER () AS tag_id,                  -- id used by the resolve step
                src.*,                                            -- every column from the column config
                mapped.attr_type AS canonical_type,               -- mAP attr_type, e.g. Legal Entity
                meta.metadata,                                    -- JSON built from label_names
                -- false when the AE is not in auditable_entity (FK would fail, tag is skipped and reported)
                EXISTS (SELECT 1 FROM {aeTable} ae
                        WHERE ae.ae_id = src.ae_id AND ae.ae_internal_id = src.ae_internal_id) AS ae_exists,
                -- the 4 columns below are filled by the resolve step
                NULL::varchar(20) AS match_method,
                NULL::varchar(255) AS ref_code,
                NULL::varchar(50) AS resolution_status,
                ('No enabled resolution rule for attribute type ' || mapped.attr_type)::varchar(1000) AS resolution_comment
            FROM src
            -- raw M7 attr_type to mAP attr_type; an unknown type is kept as it is
            CROSS JOIN LATERAL (
                SELECT COALESCE(
                    (SELECT tm.attr_type FROM {typeMapping} tm
                     WHERE LOWER(TRIM(tm.source_attr_type)) = LOWER(TRIM(src.attr_type)) LIMIT 1),
                    TRIM(src.attr_type)) AS attr_type
            ) mapped
            -- metadata JSON from label_names + custom_column_1..5 (DB function, see demo/07)
            CROSS JOIN LATERAL (
                SELECT {metadataFunction}(src.label_names, src.custom_column_1, src.custom_column_2,
                    src.custom_column_3, src.custom_column_4, src.custom_column_5) AS metadata
            ) meta
            -- same columns as DISTINCT ON; for a tie the first raw attr_type wins
            ORDER BY src.ae_id, src.ae_internal_id, mapped.attr_type, src.source_attr_id,
                     COALESCE(meta.metadata ->> 'type', ''), src.attr_type""";

    /** Step 2, once per rule: count the tag's candidates in the master table and set the resolution. */
    private static final String RESOLVE = """
            UPDATE {tags} t
            SET match_method = :method,                                   -- DIRECT, INDIRECT or NAME
                ref_code = CASE WHEN c.found = 1 THEN c.first_code END,  -- master key, only for exactly 1 match
                -- 0 matches, more than 1, 1 active, 1 inactive
                resolution_status = CASE WHEN c.found = 0 THEN 'UNMATCHED'
                                         WHEN c.found > 1 THEN 'AMBIGUOUS'
                                         WHEN c.active THEN 'RESOLVED'
                                         ELSE 'MASTER_INACTIVE' END,
                -- a short reason a person can read (NULL when RESOLVED)
                resolution_comment = CASE WHEN c.found = 0 THEN 'No ' || :master || ' row where ' || :masterColumn
                                                               || ' = ''' || COALESCE(c.value, '') || ''''
                                          WHEN c.found > 1 THEN c.found || ' ' || :master || ' rows match: '
                                                               || c.codes || CASE WHEN c.found > 3 THEN ', ...' ELSE '' END
                                          WHEN c.active THEN NULL
                                          ELSE c.first_code || ' is inactive in ' || :master END
            -- c = per tag, how many master rows match it
            FROM (
                SELECT g.tag_id,
                    MIN({value}) AS value,                        -- the value we looked up
                    COUNT(m.{key}) AS found,                      -- number of matching master rows
                    bool_or(m."is_active") AS active,             -- is the match active
                    MIN(m.{key}::text) AS first_code,             -- the master key when there is one match
                    -- first 3 codes ("[1 : 3]" has spaces so Spring does not read ":3" as a parameter)
                    array_to_string((array_agg(m.{key}::text ORDER BY m.{key}::text))[1 : 3], ', ') AS codes
                FROM {tags} g
                LEFT JOIN {masterTable} m ON {match}              -- LEFT JOIN keeps tags with 0 matches
                WHERE g.canonical_type = :attrType               -- only the tags of this rule
                GROUP BY g.tag_id
            ) c
            WHERE t.tag_id = c.tag_id""";

    /** Step 3. Insert new tags, update changed ones (origin M7 only), and count both. */
    private static final String UPSERT = """
            WITH written AS (
                -- new tags are inserted as origin M7
                INSERT INTO {target} AS a (ae_id, ae_internal_id, attr_type, attr_name, attr_status, source_attr_id,
                    attr_desc, metadata, ref_code, resolution_status, resolution_comment, match_method, origin,
                    transformation_id, modified_on, modified_by, removed_from_source_on)
                SELECT ae_id, ae_internal_id, canonical_type, attr_name,
                    -- not in the master (or inactive there): the tag is written inactive (amber in the UI)
                    CASE WHEN resolution_status IN ('UNMATCHED', 'MASTER_INACTIVE') THEN :inactive
                         ELSE attr_status END, source_attr_id,
                    attr_desc, metadata, ref_code, resolution_status, resolution_comment, match_method, 'M7',
                    :tid, (NOW() AT TIME ZONE 'UTC'), :by, NULL
                FROM {tags}
                WHERE ae_exists                                   -- skip tags of an unknown AE
                -- same natural key as the unique index uq_ae_attribute_natural_key_v5
                ON CONFLICT (ae_id, ae_internal_id, attr_type, source_attr_id, COALESCE(metadata ->> 'type', ''))
                -- existing tag: take the new values, clear removed_from_source_on, version + 1
                DO UPDATE SET attr_name = EXCLUDED.attr_name, attr_status = EXCLUDED.attr_status,
                    attr_desc = EXCLUDED.attr_desc, metadata = EXCLUDED.metadata, ref_code = EXCLUDED.ref_code,
                    resolution_status = EXCLUDED.resolution_status, resolution_comment = EXCLUDED.resolution_comment,
                    match_method = EXCLUDED.match_method, removed_from_source_on = NULL,
                    transformation_id = EXCLUDED.transformation_id, modified_on = EXCLUDED.modified_on,
                    modified_by = EXCLUDED.modified_by, version = a.version + 1
                WHERE a.origin = 'M7'                             -- never touch tags added in mAP
                  -- only when something changed, so version does not grow on every run
                  AND (a.attr_name, a.attr_status, a.attr_desc, a.metadata, a.ref_code, a.resolution_status,
                       a.resolution_comment, a.match_method, a.removed_from_source_on)
                      IS DISTINCT FROM (EXCLUDED.attr_name, EXCLUDED.attr_status, EXCLUDED.attr_desc, EXCLUDED.metadata,
                       EXCLUDED.ref_code, EXCLUDED.resolution_status, EXCLUDED.resolution_comment,
                       EXCLUDED.match_method, NULL::timestamp)
                RETURNING (xmax = 0) AS is_insert                 -- true = inserted, false = updated
            )
            -- unchanged tags are not in written, so the Java side works them out from tags
            SELECT COUNT(*) FILTER (WHERE is_insert) AS inserted,
                   COUNT(*) FILTER (WHERE NOT is_insert) AS updated,
                   (SELECT COUNT(*) FROM {tags} WHERE ae_exists) AS tags
            FROM written""";

    /** Step 4. An M7 tag in the target that is no longer in the source (same natural key). */
    private static final String REMOVED_FROM_SOURCE = """
            a.origin = 'M7' AND a.removed_from_source_on IS NULL  -- a current M7 tag
              -- that has no tag with the same natural key in this run
              AND NOT EXISTS (SELECT 1 FROM {tags} g
                              WHERE g.ae_exists AND g.ae_id = a.ae_id AND g.ae_internal_id = a.ae_internal_id
                                AND g.canonical_type = a.attr_type
                                AND g.source_attr_id IS NOT DISTINCT FROM a.source_attr_id
                                AND COALESCE(g.metadata ->> 'type', '') = COALESCE(a.metadata ->> 'type', ''))""";

    /** Step 5. Tags someone should look at. */
    private static final String PROBLEMS = """
            -- error type, readable key and reason for each tag a person should look at
            SELECT CASE WHEN NOT ae_exists THEN 'UNMATCHED_JOIN' ELSE resolution_status END AS error_type,
                concat_ws(' | ', ae_id, ae_internal_id, canonical_type, source_attr_id) AS business_key,
                CASE WHEN NOT ae_exists THEN 'Auditable entity ' || ae_id || ' / ' || ae_internal_id
                                             || ' is not in auditable_entity; tag skipped'
                     ELSE resolution_comment END AS detail
            FROM {tags}
            WHERE NOT ae_exists OR resolution_status IN ('UNMATCHED', 'AMBIGUOUS')
            ORDER BY 2
            LIMIT {limit}""";

    private AeAttributeSql() {
    }

    /**
     * Step 1. Creates the temp table of tags.
     *
     * @param sourceRows the engine's WITH clause ending in {@code src} (filtered source rows)
     * @param aeTable    "schema"."table" of auditable_entity (to flag tags of an unknown AE)
     */
    public static String buildTags(String sourceRows, String aeTable) {
        return Sql.fill(BUILD_TAGS,
                "tags", TAGS,
                "sourceRows", sourceRows,
                "aeTable", aeTable,
                "typeMapping", Sql.table(Tables.SCHEMA, Tables.AE_ATTRIBUTE_TYPE_MAPPING),
                "metadataFunction", Sql.table(Tables.SCHEMA, Tables.AE_ATTRIBUTE_METADATA_FUNCTION));
    }

    /** Step 2. The enabled resolution rules, one per mAP attr_type. */
    public static String rules() {
        return "SELECT attr_type, method, source_field, master_table, master_column FROM "
                + Sql.table(Tables.SCHEMA, Tables.AE_ATTRIBUTE_RESOLUTION_CONFIG) + " WHERE enabled ORDER BY id";
    }

    /** Step 2. The MASTER job that loads a master table: its schema and its (one) business key column. */
    public static String masterJob() {
        return "SELECT target_schema, business_key_column[1] AS key_column,"
                + " cardinality(business_key_column) AS key_parts FROM " + Sql.table(Tables.SCHEMA, Tables.JOB_CONFIG)
                + " WHERE job_type = 'MASTER' AND target_table = :table";
    }

    /**
     * Step 2. Resolves the tags of one attr_type against its master table.
     *
     * @param masterTable "schema"."table" of the master
     * @param masterKey   the master's business key column (becomes ref_code)
     * @param method      DIRECT, INDIRECT or NAME
     * @param sourceField the tag column to look up
     * @param masterColumn the master column it must equal
     */
    public static String resolve(String masterTable, String masterKey, String method, String sourceField,
            String masterColumn) {
        String tagValue = tagValue(method, sourceField);
        return Sql.fill(RESOLVE,
                "tags", TAGS,
                "masterTable", masterTable,
                "key", Sql.quote(masterKey),                          // becomes ref_code
                "value", tagValue,                                    // what the tag looks up
                "match", masterValue(method, masterColumn) + " = " + tagValue); // the join condition
    }

    /** Step 3. Insert new tags and update changed ones; returns inserted, updated and tags. */
    public static String upsert(String target) {
        return Sql.fill(UPSERT, "tags", TAGS, "target", target);
    }

    /** Step 4. How many current M7 tags would be removed, out of how many. */
    public static String countRemoved(String target) {
        // Two scalar sub-queries: Postgres turns the NOT EXISTS into a fast anti-join.
        // (Inside COUNT(*) FILTER it ran once per row and hung on large tables.)
        return "SELECT (SELECT COUNT(*) FROM " + target + " a WHERE " + removed() + ") AS removed,"
                + " (SELECT COUNT(*) FROM " + target + " a"
                + " WHERE a.origin = 'M7' AND a.removed_from_source_on IS NULL) AS current";
    }

    /** Step 1b. Refreshes planner stats on the temp table, so steps 2-4 pick good plans. */
    public static String analyzeTags() {
        return "ANALYZE " + TAGS;
    }

    /** Step 4. Marks the removed tags inactive (never deleted). */
    public static String inactivateRemoved(String target) {
        return "UPDATE " + target + " a SET attr_status = :inactive,"
                + " removed_from_source_on = (NOW() AT TIME ZONE 'UTC'), modified_on = (NOW() AT TIME ZONE 'UTC'),"
                + " modified_by = :by, transformation_id = :tid, version = a.version + 1 WHERE " + removed();
    }

    /** Step 5. UNMATCHED / AMBIGUOUS tags and tags of an unknown AE, at most {@code limit} rows. */
    public static String problems(int limit) {
        return Sql.fill(PROBLEMS, "tags", TAGS, "limit", String.valueOf(limit));
    }

    /** The counts behind the run's one-line summary. */
    public static String summary() {
        return "SELECT COUNT(*) AS total,"
                + " COUNT(*) FILTER (WHERE resolution_status = 'RESOLVED') AS resolved,"
                + " COUNT(*) FILTER (WHERE resolution_status = 'UNMATCHED') AS unmatched,"
                + " COUNT(*) FILTER (WHERE resolution_status = 'AMBIGUOUS') AS ambiguous,"
                + " COUNT(*) FILTER (WHERE resolution_status = 'MASTER_INACTIVE') AS inactive,"
                + " COUNT(*) FILTER (WHERE match_method IS NULL) AS no_rule,"
                + " COUNT(*) FILTER (WHERE NOT ae_exists) AS unknown_ae,"
                + " COUNT(*) FILTER (WHERE ae_exists AND resolution_status IN ('UNMATCHED', 'MASTER_INACTIVE'))"
                + " AS written_inactive FROM " + TAGS;
    }

    /** The condition "this target tag is no longer in the source". */
    private static String removed() {
        return Sql.fill(REMOVED_FROM_SOURCE, "tags", TAGS);
    }

    /**
     * The tag's value to look up. DIRECT / INDIRECT: trimmed, without {}, quotes and commas (M7 sometimes sends
     * "{123}"). NAME: trimmed and lower case.
     */
    static String tagValue(String method, String sourceField) {
        String field = "g." + Sql.quote(sourceField) + "::text";
        return "NAME".equals(method)
                ? "LOWER(TRIM(" + field + "))"
                : "TRIM(regexp_replace(" + field + ", '[{}\"'',]', '', 'g'))";
    }

    /** The master column, normalized the same way as the tag value (NAME = lower case). */
    static String masterValue(String method, String masterColumn) {
        String column = "m." + Sql.quote(masterColumn) + "::text";
        return "NAME".equals(method) ? "LOWER(TRIM(" + column + "))" : "TRIM(" + column + ")";
    }
}
