-- Explicit per-purpose placement. No repository, business lifetime or grants are inferred.
CREATE TABLE summer_plugin_file_policy (
    policy_key VARCHAR(185) NOT NULL PRIMARY KEY,
    plugin_id VARCHAR(120) NOT NULL,
    file_category VARCHAR(64) NOT NULL,
    repository_id CHAR(36),
    folder VARCHAR(1024) NOT NULL,
    pending_minutes INT NOT NULL,
    retention_days INT NOT NULL,
    revision BIGINT NOT NULL,
    CONSTRAINT fk_plugin_file_policy_repo FOREIGN KEY (repository_id) REFERENCES summer_file_repository(id)
);
CREATE TABLE summer_plugin_attachment (
    attachment_id VARCHAR(36) NOT NULL PRIMARY KEY,
    policy_key VARCHAR(185) NOT NULL,
    binding_key VARCHAR(64) NOT NULL,
    request_key VARCHAR(64) NOT NULL UNIQUE,
    repository_id CHAR(36),
    folder VARCHAR(1024) NOT NULL,
    original_name VARCHAR(120) NOT NULL,
    content_digest VARCHAR(64) NOT NULL,
    byte_count INT NOT NULL,
    retention_days INT NOT NULL,
    state VARCHAR(24) NOT NULL,
    created_ms BIGINT NOT NULL,
    due_ms BIGINT NOT NULL,
    retries INT NOT NULL,
    CONSTRAINT fk_plugin_attachment_repo FOREIGN KEY (repository_id) REFERENCES summer_file_repository(id),
    CONSTRAINT fk_plugin_attachment_policy FOREIGN KEY (policy_key) REFERENCES summer_plugin_file_policy(policy_key),
    INDEX idx_plugin_attachment_binding(binding_key, state, created_ms),
    INDEX idx_plugin_attachment_pending(state, due_ms)
);
