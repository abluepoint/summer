package com.abluepoint.summer.sample.storage;

import jakarta.persistence.*;

@Entity
@Table(name = "summer_plugin_file_policy")
class PluginFilePolicyEntity {
    @Id @Column(name="policy_key",length=185) String key;
    @Column(name="plugin_id",length=120,nullable=false) String plugin;
    @Column(name="file_category",length=64,nullable=false) String category;
    @ManyToOne @JoinColumn(name="repository_id",columnDefinition="char(36)") FileRepositoryEntity repository;
    @Column(length=1024,nullable=false) String folder;
    @Column(name="pending_minutes",nullable=false) int pendingMinutes;
    @Column(name="retention_days",nullable=false) int retentionDays;
    @Column(nullable=false) long revision;

    protected PluginFilePolicyEntity() {}

    PluginFilePolicyEntity(String key, String plugin, String category) {
        this.key = key;
        this.plugin = plugin;
        this.category = category;
    }

    PluginFileStore.Policy view() {
        return new PluginFileStore.Policy(plugin,category,repository.id(),folder,pendingMinutes,retentionDays,revision);
    }
}
