ALTER TABLE summer_agent_runtime_connection
    ADD COLUMN app_server_address VARCHAR(128) NULL,
    ADD COLUMN rathole_pair_id VARCHAR(36) NULL;
