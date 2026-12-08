ALTER TABLE summer_agent_runtime_connection
    ADD COLUMN maintenance BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN directory_repository_id CHAR(36) NULL,
    ADD COLUMN repository_directory VARCHAR(1024) NULL,
    ADD COLUMN runtime_local_directory VARCHAR(4096) NULL;
