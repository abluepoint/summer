CREATE TABLE summer_mail_template (
    id INT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    code VARCHAR(64) NOT NULL,
    mail_account_id INT NOT NULL,
    sender_name VARCHAR(100) NOT NULL DEFAULT '',
    subject VARCHAR(255) NOT NULL,
    content MEDIUMTEXT NOT NULL,
    version BIGINT NOT NULL DEFAULT 1,
    CONSTRAINT uq_summer_mail_template_code UNIQUE (code),
    CONSTRAINT fk_summer_mail_template_account FOREIGN KEY (mail_account_id)
        REFERENCES summer_mail_account (id)
);
