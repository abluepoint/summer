ALTER TABLE summer_auth_user
    ADD COLUMN two_step_email_enabled BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE summer_auth_user
    ADD COLUMN two_step_totp_cipher VARCHAR(255);

ALTER TABLE summer_auth_user
    ADD COLUMN two_step_totp_last_counter BIGINT;
