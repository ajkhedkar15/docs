package com.ss.corp.map.recommendation.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

/**
 * One recommendation rule: the mapping table that links a driver attribute type (EST) to a target type
 * (APPLICATION), and the master table that holds the target's name. Read-only here.
 */
@Entity
@Immutable
@Table(schema = "aur_map_app", name = "recommendation_rule_config")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class RecommendationRuleConfig {

    @Id
    @Column(name = "rule_code")
    private String ruleCode;

    @Column(name = "driver_attr_type")
    private String driverAttrType;

    @Column(name = "target_attr_type")
    private String targetAttrType;

    @Column(name = "mapping_source")
    private String mappingSource;

    @Column(name = "driver_column")
    private String driverColumn;

    @Column(name = "target_column")
    private String targetColumn;

    @Column(name = "evidence_column")
    private String evidenceColumn;

    @Column(name = "mapping_active_column")
    private String mappingActiveColumn;

    @Column(name = "master_source")
    private String masterSource;

    @Column(name = "master_id_column")
    private String masterIdColumn;

    @Column(name = "master_name_column")
    private String masterNameColumn;

    @Column(name = "master_active_column")
    private String masterActiveColumn;

    @Column(name = "relationship_path")
    private String relationshipPath;

    @Column(name = "reason_template")
    private String reasonTemplate;

    @Column(name = "detailed_reason_template")
    private String detailedReasonTemplate;

    @Column(name = "enabled")
    private boolean enabled;
}
