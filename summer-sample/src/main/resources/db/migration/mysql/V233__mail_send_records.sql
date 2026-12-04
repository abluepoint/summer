CREATE TABLE summer_mail_send_record (
    id CHAR(36) PRIMARY KEY,
    account_id INT NOT NULL,
    sender_email VARCHAR(254) NOT NULL,
    sender_name VARCHAR(100) NOT NULL,
    recipient_email VARCHAR(254) NOT NULL,
    subject VARCHAR(255) NOT NULL,
    status VARCHAR(16) NOT NULL,
    reason VARCHAR(32),
    smtp_code SMALLINT,
    started_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    finished_at TIMESTAMP(6) NULL,
    CONSTRAINT ck_mail_send_record_status CHECK (status IN ('ACCEPTED', 'FAILED', 'UNCONFIRMED'))
);

CREATE INDEX ix_mail_send_record_started ON summer_mail_send_record (started_at, id);
CREATE INDEX ix_mail_send_record_status ON summer_mail_send_record (status, started_at, id);
