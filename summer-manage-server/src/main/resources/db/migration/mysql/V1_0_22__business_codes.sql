-- NULL preserves historical records, existing primary keys and rolling upgrade compatibility.
ALTER TABLE summer_task_definition
    ADD COLUMN business_code VARCHAR(48),
    ADD COLUMN creation_key CHAR(64),
    ADD COLUMN creation_fingerprint CHAR(64),
    ADD CONSTRAINT uk_task_code UNIQUE (enterprise_id, business_code),
    ADD CONSTRAINT uk_task_creation_key UNIQUE (enterprise_id, creation_key);

ALTER TABLE summer_task_execution
    ADD COLUMN business_code VARCHAR(48),
    ADD CONSTRAINT uk_execution_code UNIQUE (enterprise_id, business_code);

ALTER TABLE summer_execution_project
    ADD COLUMN business_code VARCHAR(48),
    ADD CONSTRAINT uk_project_code UNIQUE (enterprise, business_code);

ALTER TABLE summer_mail_send_record
    ADD COLUMN business_code VARCHAR(48),
    ADD CONSTRAINT uk_mail_record_code UNIQUE (business_code);
