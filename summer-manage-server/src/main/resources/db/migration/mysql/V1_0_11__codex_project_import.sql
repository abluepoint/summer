ALTER TABLE summer_execution_project
    ADD COLUMN codex_project_id VARCHAR(36),
    ADD CONSTRAINT uk_execution_project_codex UNIQUE (enterprise, subject, codex_project_id);
