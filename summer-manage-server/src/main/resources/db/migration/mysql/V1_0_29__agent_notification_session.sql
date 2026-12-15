-- Earlier notifications do not contain a reliable session identifier.
ALTER TABLE summer_system_message
    ADD COLUMN agent_enterprise_id VARCHAR(64) NULL,
    ADD COLUMN agent_session_id VARCHAR(36) NULL,
    ADD COLUMN agent_thread_id VARCHAR(36) NULL;
