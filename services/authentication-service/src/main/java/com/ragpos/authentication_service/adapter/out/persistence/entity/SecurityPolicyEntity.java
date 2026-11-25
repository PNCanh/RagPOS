package com.ragpos.authentication_service.adapter.out.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "security_policies")
public class SecurityPolicyEntity {

    @Id
    @Column(name = "policy_key", nullable = false, length = 80)
    private String policyKey;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "policy_value", nullable = false)
    private Map<String, Object> policyValue;

    @Column(name = "modified_by", nullable = false)
    private UUID modifiedBy;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    @PreUpdate
    void touchUpdatedAt() {
        updatedAt = Instant.now();
    }

    public String getPolicyKey() {
        return policyKey;
    }

    public void setPolicyKey(String policyKey) {
        this.policyKey = policyKey;
    }

    public Map<String, Object> getPolicyValue() {
        return policyValue;
    }

    public void setPolicyValue(Map<String, Object> policyValue) {
        this.policyValue = policyValue;
    }

    public UUID getModifiedBy() {
        return modifiedBy;
    }

    public void setModifiedBy(UUID modifiedBy) {
        this.modifiedBy = modifiedBy;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
