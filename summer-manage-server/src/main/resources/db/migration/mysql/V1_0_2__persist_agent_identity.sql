CREATE TABLE summer_agent (
    agent_id VARCHAR(64) NOT NULL PRIMARY KEY,
    enterprise_id VARCHAR(64) NOT NULL,
    principal_id VARCHAR(64) NOT NULL,
    agent_code LONGTEXT NOT NULL,
    code_hash VARCHAR(64) NOT NULL,
    name LONGTEXT NOT NULL,
    description LONGTEXT,
    owner_member_id LONGTEXT,
    runtime_type LONGTEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    version BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_summer_agent_code UNIQUE (enterprise_id, code_hash),
    CONSTRAINT uk_summer_agent_tenant_id UNIQUE (enterprise_id, agent_id)
);

CREATE TABLE summer_agent_instance (
    instance_id VARCHAR(64) NOT NULL PRIMARY KEY,
    enterprise_id VARCHAR(64) NOT NULL,
    agent_id VARCHAR(64) NOT NULL,
    runtime_id LONGTEXT NOT NULL,
    runtime_hash VARCHAR(64) NOT NULL,
    workload_identity LONGTEXT NOT NULL,
    attestation_type LONGTEXT,
    attestation_digest LONGTEXT,
    environment LONGTEXT,
    status VARCHAR(32) NOT NULL,
    started_at TIMESTAMP(6) NOT NULL,
    last_seen_at TIMESTAMP(6) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    version BIGINT NOT NULL,
    CONSTRAINT fk_summer_agent_instance FOREIGN KEY (enterprise_id, agent_id)
        REFERENCES summer_agent (enterprise_id, agent_id),
    CONSTRAINT uk_summer_agent_instance_owner UNIQUE (enterprise_id, agent_id, instance_id),
    INDEX ix_summer_agent_instance_runtime (agent_id, status, runtime_hash)
);

CREATE TABLE summer_agent_audit (
    audit_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    enterprise_id VARCHAR(64) NOT NULL,
    agent_id VARCHAR(64) NOT NULL,
    instance_id VARCHAR(64),
    action VARCHAR(64) NOT NULL,
    principal LONGTEXT NOT NULL,
    request_id VARCHAR(128) NOT NULL,
    occurred_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_summer_agent_audit FOREIGN KEY (enterprise_id, agent_id)
        REFERENCES summer_agent (enterprise_id, agent_id),
    CONSTRAINT fk_summer_agent_audit_instance FOREIGN KEY (enterprise_id, agent_id, instance_id)
        REFERENCES summer_agent_instance (enterprise_id, agent_id, instance_id),
    INDEX ix_summer_agent_audit_order (enterprise_id, agent_id, audit_id)
);

CREATE TABLE summer_agent_receipt (
    receipt_id VARCHAR(64) NOT NULL PRIMARY KEY,
    fingerprint VARCHAR(64) NOT NULL,
    result LONGTEXT NOT NULL
);
