CREATE TABLE summer_execution_project (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    enterprise VARCHAR(64) NOT NULL,
    subject VARCHAR(128) NOT NULL,
    name VARCHAR(120) NOT NULL,
    runtime_id VARCHAR(36) NOT NULL,
    local_directory VARCHAR(4096) NOT NULL,
    repository_id VARCHAR(36) NOT NULL,
    repository_directory VARCHAR(1024) NOT NULL,
    revision BIGINT NOT NULL,
    CONSTRAINT uk_execution_project_name UNIQUE (enterprise, subject, name)
);
