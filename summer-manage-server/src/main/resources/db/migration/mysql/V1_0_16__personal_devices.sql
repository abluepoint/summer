CREATE TABLE summer_personal_device (
    account_id BIGINT NOT NULL,
    fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    browser VARCHAR(32),
    operating_system VARCHAR(32),
    first_seen_at TIMESTAMP(6) NOT NULL,
    last_seen_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (account_id, fingerprint),
    CONSTRAINT fk_personal_device_account FOREIGN KEY (account_id) REFERENCES summer_auth_user(id) ON DELETE CASCADE
);
