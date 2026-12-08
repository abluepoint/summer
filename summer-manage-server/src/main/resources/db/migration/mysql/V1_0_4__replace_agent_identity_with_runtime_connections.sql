CREATE TABLE summer_agent_runtime_connection (
    runtime_id VARCHAR(36) NOT NULL PRIMARY KEY,
    enterprise_id VARCHAR(64) NOT NULL,
    name VARCHAR(120) NOT NULL,
    provider VARCHAR(32) NOT NULL,
    token_hash VARCHAR(64) NOT NULL,
    enabled BOOLEAN NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    last_seen_at TIMESTAMP(6) NULL,
    CONSTRAINT uk_summer_agent_runtime_name UNIQUE (enterprise_id, name)
);

DROP TABLE summer_agent_audit;
DROP TABLE summer_agent_receipt;
DROP TABLE summer_agent_instance;
DROP TABLE summer_agent;
