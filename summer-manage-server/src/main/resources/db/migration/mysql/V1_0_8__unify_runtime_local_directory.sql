ALTER TABLE summer_agent_runtime_connection
    ADD COLUMN local_directory_configured BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE summer_agent_runtime_connection
SET local_directory_configured = TRUE
WHERE runtime_local_directory IS NOT NULL;

UPDATE summer_agent_runtime_connection
SET runtime_local_directory = default_file_path
WHERE runtime_local_directory IS NULL AND default_file_path IS NOT NULL;

ALTER TABLE summer_agent_runtime_connection
    DROP COLUMN default_file_path;
