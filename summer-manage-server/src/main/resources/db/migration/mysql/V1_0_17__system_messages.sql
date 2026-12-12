CREATE TABLE summer_system_message (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    account_id BIGINT NOT NULL,
    title VARCHAR(160) NOT NULL,
    content TEXT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    read_at TIMESTAMP(6) NULL,
    INDEX ix_system_message_account (account_id, id),
    INDEX ix_system_message_unread (account_id, read_at, id),
    CONSTRAINT fk_system_message_account FOREIGN KEY (account_id) REFERENCES summer_auth_user(id) ON DELETE CASCADE
);
