package com.abluepoint.summer.sample.plugin;

import jakarta.persistence.*;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.Instant;

@Entity
@Table(name = "summer_plugin_operation")
class PluginOperation {
    @Id @Column(name = "operation_id", length = 64) String id;
    @Column(name = "plugin_id", nullable = false, length = 120) String pluginId;
    @Column(nullable = false, length = 200) String actor;
    @Column(name = "request_id", nullable = false, length = 200) String requestId;
    @Column(name = "action_name", nullable = false, length = 24) String action;
    @Column(name = "expected_revision", nullable = false) long expectedRevision;
    @Column(nullable = false, length = 64) String fingerprint;
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.LONG32VARCHAR)
    @Column(name = "result_json", nullable = false) String result;
    @Column(name = "created_at", nullable = false) Instant createdAt;

    protected PluginOperation() {}

    PluginOperation(String id, String pluginId, String actor, String requestId, String action,
                    long expectedRevision, String fingerprint, String result) {
        this.id = id;
        this.pluginId = pluginId;
        this.actor = actor;
        this.requestId = requestId;
        this.action = action;
        this.expectedRevision = expectedRevision;
        this.fingerprint = fingerprint;
        this.result = result;
        this.createdAt = Instant.now();
    }
}

interface PluginOperations extends JpaRepository<PluginOperation, String> {
    org.springframework.data.domain.Page<PluginOperation> findByPluginId(
            String pluginId, org.springframework.data.domain.Pageable page);
}
