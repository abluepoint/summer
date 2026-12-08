ALTER TABLE summer_agent_runtime_connection
    ADD COLUMN max_concurrency INT NOT NULL DEFAULT 1;
