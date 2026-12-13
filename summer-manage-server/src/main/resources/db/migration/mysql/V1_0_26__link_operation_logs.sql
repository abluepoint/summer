-- Historical events and application-specific audit entries have no inferred target.
ALTER TABLE summer_op_log
    ADD COLUMN table_name VARCHAR(64) NULL,
    ADD COLUMN field_name VARCHAR(64) NULL;

ALTER TABLE summer_system_message
    ADD COLUMN send_log_id VARCHAR(36) NULL,
    ADD COLUMN history_delete_log_id VARCHAR(36) NULL,
    ADD INDEX ix_message_send_log (send_log_id),
    ADD INDEX ix_message_history_delete_log (history_delete_log_id);

ALTER TABLE summer_interface_resource
    ADD COLUMN log_action VARCHAR(80) NULL,
    ADD COLUMN log_action_version BIGINT NOT NULL DEFAULT 0;
