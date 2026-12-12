ALTER TABLE summer_system_message
    ADD COLUMN sent_by VARCHAR(128) NULL,
    ADD COLUMN cleared_at TIMESTAMP(6) NULL,
    ADD INDEX ix_system_message_inbox (account_id, cleared_at, id);
