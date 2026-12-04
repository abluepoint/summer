CREATE TABLE summer_mail_account (
    id INT AUTO_INCREMENT PRIMARY KEY,
    email VARCHAR(254) NOT NULL,
    username VARCHAR(255) NOT NULL,
    password_cipher TEXT NOT NULL,
    smtp_host VARCHAR(253) NOT NULL,
    smtp_port INT NOT NULL,
    ssl_enabled BOOLEAN NOT NULL,
    starttls_enabled BOOLEAN NOT NULL,
    remark VARCHAR(500),
    version BIGINT NOT NULL DEFAULT 1,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
);
