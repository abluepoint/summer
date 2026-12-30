package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.plugin.api.PluginRelease;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "summer_plugin")
@org.hibernate.annotations.SQLRestriction("plugin_source = 'OSGI'")
class PluginEntity {
    @Id @Column(name = "plugin_id", length = 120, nullable = false) private String pluginId;
    @Column(name = "version", length = 40, nullable = false) private String version;
    @Column(name = "artifact_digest", length = 180, nullable = false) private String artifactDigest;
    @Enumerated(EnumType.STRING) @Column(name = "status", length = 24, nullable = false) private PluginStatus status;
    // Existing schemas require a value. New uploads make no assertion about publisher trust.
    @Column(name = "trusted_flag", nullable = false) private boolean legacyTrusted;
    @Column(name = "diagnostic", length = 500, nullable = false) private String diagnostic;
    @Column(name = "revision", nullable = false) private long revision;
    @Column(name = "registered_by", length = 200) private String registeredBy;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;
    @Column(name = "updated_at", nullable = false) private Instant updatedAt;

    @Column(name = "plugin_source", length = 16, nullable = false, updatable = false)
    private String source = "OSGI";
    @Column(name = "display_name", length = 200) private String displayName;

    @Column(name = "install_id", length = 36, nullable = false)
    private String installId;

    String installId() { return installId; }
    String displayName() { return displayName; }
    String registeredBy() { return registeredBy; }
    Instant createdAt() { return createdAt; }
    Instant updatedAt() { return updatedAt; }
    void displayName(String displayName) { this.displayName = displayName; }

    protected PluginEntity() {}

    PluginEntity(PluginRelease release, String actor) {
        pluginId = release.pluginId();
        createdAt = Instant.now();
        register(release, actor);
    }

    void reinstall(PluginRelease release, String actor) {
        if (status != PluginStatus.UNINSTALLED || !pluginId.equals(release.pluginId()))
            throw new IllegalStateException("Cannot replace an existing plugin");
        register(release, actor);
    }

    private void register(PluginRelease release, String actor) {
        installId = java.util.UUID.randomUUID().toString();
        version = release.version();
        artifactDigest = release.artifactDigest();
        registeredBy = actor;
        legacyTrusted = false;
        setStatus(PluginStatus.REGISTERED, "Feature verified");
    }

    void setStatus(PluginStatus status, String diagnostic) { this.status = status; this.diagnostic = diagnostic; this.revision++; this.updatedAt = Instant.now(); }
    String pluginId() { return pluginId; } String version() { return version; } String artifactDigest() { return artifactDigest; }
    PluginStatus status() { return status; } String diagnostic() { return diagnostic; }
    long revision() { return revision; }
}
