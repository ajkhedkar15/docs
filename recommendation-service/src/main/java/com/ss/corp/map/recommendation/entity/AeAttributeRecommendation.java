package com.ss.corp.map.recommendation.entity;

import com.ss.corp.map.recommendation.model.ReasonType;
import com.ss.corp.map.recommendation.model.RecommendationStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** One stored recommendation: one row per AE + target type + target id. */
@Entity
@Table(schema = "aur_map_app", name = "ae_attribute_recommendation")
@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AeAttributeRecommendation {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "ae_id", nullable = false, updatable = false)
    private String aeId;

    @Column(name = "ae_internal_id")
    private String aeInternalId;

    @Column(name = "attr_type", nullable = false, updatable = false)
    private String attrType;

    @Column(name = "attr_id", nullable = false, updatable = false)
    private String attrId;

    @Column(name = "attr_name", nullable = false)
    private String attrName;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private RecommendationStatus status;

    @Column(name = "rule_code", nullable = false)
    private String ruleCode;

    @Column(name = "relationship_path")
    private String relationshipPath;

    @Enumerated(EnumType.STRING)
    @Column(name = "reason_type", nullable = false)
    private ReasonType reasonType;

    @Column(name = "reason_text", nullable = false)
    private String reasonText;

    /** The evidence as JSON text, stored in a jsonb column. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "evidence", columnDefinition = "jsonb")
    private String evidence;

    @Column(name = "created_on", nullable = false, updatable = false)
    private Instant createdOn;

    @Column(name = "created_by", nullable = false, updatable = false)
    private String createdBy;

    @Column(name = "modified_on", nullable = false)
    private Instant modifiedOn;

    @Column(name = "modified_by", nullable = false)
    private String modifiedBy;

    public static AeAttributeRecommendation create(String aeId, String attrType, String attrId, String user, Instant now) {
        AeAttributeRecommendation row = new AeAttributeRecommendation();
        row.id = UUID.randomUUID();
        row.aeId = aeId;
        row.attrType = attrType;
        row.attrId = attrId;
        row.createdOn = now;
        row.createdBy = user;
        return row;
    }
}
