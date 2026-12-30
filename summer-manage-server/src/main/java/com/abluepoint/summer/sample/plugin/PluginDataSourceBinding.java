package com.abluepoint.summer.sample.plugin;

import jakarta.persistence.*;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Entity
@Table(name = "summer_plugin_data_source", uniqueConstraints =
        @UniqueConstraint(columnNames = {"plugin_id", "revision"}))
class PluginDataSourceBinding {
    @Id @Column(name = "operation_id", length = 64) String operationId;
    @Column(length = 64, nullable = false) String fingerprint;
    @Column(name = "plugin_id", length = 120, nullable = false) String pluginId;
    @Column(nullable = false) long revision;
    @Column(nullable = false) boolean removed;
    @Column(name = "isolation_mode", length = 20, nullable = false) String mode;
    @Column(name = "table_prefix", length = 32) String tablePrefix;
    @Column(name = "schema_name", length = 48) String schemaName;
    @Column(name = "initialize_tables", nullable = false) boolean initialize;
    @Column(name = "source_bean", length = 120, nullable = false) String sourceBean;
    @Column(name = "migration_bean", length = 120) String migrationBean;
    @Column(length = 200, nullable = false) String actor;
    @Column(name = "request_id", length = 200, nullable = false) String requestId;
    @Column(name = "changed_at", nullable = false) Instant changedAt;

    protected PluginDataSourceBinding() {}

    PluginDataSourceBinding(String operationId, String fingerprint, PluginDataSources.Input input, long revision,
                            boolean removed, String actor, String requestId) {
        this.operationId = operationId;
        this.fingerprint = fingerprint;
        this.pluginId = input.pluginId();
        this.revision = revision;
        this.removed = removed;
        this.mode = input.mode();
        this.tablePrefix = input.tablePrefix();
        this.schemaName = input.schema();
        this.initialize = input.initialize();
        this.sourceBean = input.sourceBean();
        this.migrationBean = input.migrationBean();
        this.actor = actor;
        this.requestId = requestId;
        this.changedAt = Instant.now();
    }

    PluginDataSources.Input input() {
        return new PluginDataSources.Input(pluginId, mode, tablePrefix, schemaName, initialize, sourceBean, migrationBean);
    }
}

interface PluginDataSourceBindings extends JpaRepository<PluginDataSourceBinding, String> {
    Optional<PluginDataSourceBinding> findFirstByPluginIdOrderByRevisionDesc(String pluginId);

    @Query("""
        select b from PluginDataSourceBinding b where b.removed=false and b.revision=(
          select max(c.revision) from PluginDataSourceBinding c where c.pluginId=b.pluginId
        ) order by b.pluginId
        """)
    List<PluginDataSourceBinding> currentBindings();
}
