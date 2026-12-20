package com.ss.corp.map.trans.v2.entity;

/**
 * The ONE place that names the schema of the transformation config tables. Change it here if yours differs.
 * Source and target schemas are not here: they are config (source_schema / target_schema columns).
 */
public final class Tables {

    public static final String SCHEMA = "aur_transformation";

    /** Job config table (handlers look up master jobs in it). */
    public static final String JOB_CONFIG = "transformation_job_config";

    /** AE attributes: raw M7 attr_type -> mAP attr_type. */
    public static final String AE_ATTRIBUTE_TYPE_MAPPING = "ae_attribute_type_mapping";

    /** AE attributes: how each attr_type is matched to its master table. */
    public static final String AE_ATTRIBUTE_RESOLUTION_CONFIG = "ae_attribute_resolution_config";

    /** AE attributes: DB function that builds the metadata JSON from label_names and custom_column_1..5. */
    public static final String AE_ATTRIBUTE_METADATA_FUNCTION = "ae_attribute_metadata";
    /** DB function for join normalize LIST: "a, b; c" -> {A,B,C} (trimmed, upper-cased, no blanks or duplicates). */
    public static final String SPLIT_LIST_FUNCTION = "split_list";
    /** DB function for join normalize NAME_LIST: "John A. Smith, Jane Doe" -> {JOHN SMITH, JANE DOE}. */
    public static final String NAME_LIST_FUNCTION = "name_list_keys";

    private Tables() {
    }
}
