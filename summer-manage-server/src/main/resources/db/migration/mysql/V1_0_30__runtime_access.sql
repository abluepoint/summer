ALTER TABLE summer_agent_runtime_connection
    ADD COLUMN access_version BIGINT NOT NULL DEFAULT 0,
    ADD CONSTRAINT uk_runtime_tenant_id UNIQUE (enterprise_id, runtime_id);

CREATE TABLE summer_agent_runtime_member (
    runtime_id VARCHAR(36) NOT NULL,
    enterprise_id VARCHAR(64) NOT NULL,
    member_id VARCHAR(64) NOT NULL,
    PRIMARY KEY (runtime_id, member_id),
    FOREIGN KEY (enterprise_id, runtime_id) REFERENCES summer_agent_runtime_connection(enterprise_id, runtime_id) ON DELETE CASCADE,
    FOREIGN KEY (enterprise_id, member_id) REFERENCES summer_enterprise_member(enterprise_id, member_id) ON DELETE CASCADE
);

CREATE TABLE summer_agent_runtime_group (
    runtime_id VARCHAR(36) NOT NULL,
    enterprise_id VARCHAR(64) NOT NULL,
    group_id VARCHAR(64) NOT NULL,
    PRIMARY KEY (runtime_id, group_id),
    FOREIGN KEY (enterprise_id, runtime_id) REFERENCES summer_agent_runtime_connection(enterprise_id, runtime_id) ON DELETE CASCADE,
    FOREIGN KEY (enterprise_id, group_id) REFERENCES summer_enterprise_user_group(enterprise_id, id) ON DELETE CASCADE
);
