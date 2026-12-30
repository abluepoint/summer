package com.abluepoint.summer.sample.storage;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.util.UUID;

@Entity
@Table(name="summer_plugin_attachment")
class PluginStoredFile {
    enum State { RESERVED, STAGED, LINKED, DELETE_PENDING, DELETED }

    @Id @Column(name="attachment_id",length=36) String id;
    @Column(name="policy_key",length=185,nullable=false) String policyKey;
    @Column(name="binding_key",length=64,nullable=false) String bindingKey;
    @Column(name="request_key",length=64,nullable=false,unique=true) String requestKey;
    @ManyToOne @JoinColumn(name="repository_id",columnDefinition="char(36)") FileRepositoryEntity repository;
    @Column(length=1024,nullable=false) String folder;
    @Column(name="original_name",length=120,nullable=false) String name;
    @Column(name="content_digest",length=64,nullable=false) String digest;
    @Column(name="byte_count",nullable=false) int bytes;
    @Column(name="retention_days",nullable=false) int retentionDays;
    @Enumerated(EnumType.STRING) @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable=false,length=24) State state;
    @Column(name="created_ms",nullable=false) long created;
    @Column(name="due_ms",nullable=false) long due;
    @Column(nullable=false) int retries;

    protected PluginStoredFile() {}

    PluginStoredFile(PluginFilePolicyEntity policy, String binding, String request, String name,
                     String digest, int bytes, long now) {
        id = UUID.randomUUID().toString();
        policyKey = policy.key;
        bindingKey = binding;
        requestKey = request;
        repository = policy.repository;
        folder = policy.folder;
        this.name = name;
        this.digest = digest;
        this.bytes = bytes;
        retentionDays = policy.retentionDays;
        state = State.RESERVED;
        created = now;
        due = now + policy.pendingMinutes * 60_000L;
    }

    PluginFileStore.Reference reference() { return new PluginFileStore.Reference(id,name,bytes); }
}
