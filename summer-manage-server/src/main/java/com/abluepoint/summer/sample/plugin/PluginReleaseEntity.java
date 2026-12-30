package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.plugin.api.PluginRelease;
import jakarta.persistence.*;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.Instant;
import java.util.Optional;

@Entity
@Table(name = "summer_plugin_release", uniqueConstraints =
        @UniqueConstraint(name = "uk_plugin_release_version", columnNames = {"plugin_id", "version"}))
class PluginReleaseEntity {
    @Id @Column(name = "artifact_digest", length = 71) String digest;
    @Column(name = "plugin_id", nullable = false, length = 120) String pluginId;
    @Column(nullable = false, length = 40) String version;
    @Column(nullable = false, length = 120) String publisher;
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.LONG32VARCHAR)
    @Column(name = "release_manifest", nullable = false) String manifest;
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.LONG32VARCHAR)
    @Column(name = "snapshot_json", nullable = false) String snapshot;
    @Column(name = "created_at", nullable = false) Instant createdAt;

    protected PluginReleaseEntity() {}

    PluginReleaseEntity(PluginRelease release, String snapshot) {
        digest = release.artifactDigest();
        pluginId = release.pluginId();
        version = release.version();
        publisher = release.publisher();
        manifest = release.canonical();
        this.snapshot = snapshot;
        createdAt = Instant.now();
    }
}

interface PluginReleases extends JpaRepository<PluginReleaseEntity, String> {
    Optional<PluginReleaseEntity> findByPluginIdAndVersion(String pluginId, String version);
}
