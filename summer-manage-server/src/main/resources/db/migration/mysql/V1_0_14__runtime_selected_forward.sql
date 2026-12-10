ALTER TABLE summer_agent_runtime_connection
    ADD COLUMN app_server_forward_id VARCHAR(36) NULL,
    ADD CONSTRAINT uk_runtime_app_server_forward UNIQUE (app_server_forward_id);
