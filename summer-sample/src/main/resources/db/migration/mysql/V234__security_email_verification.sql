ALTER TABLE summer_auth_user
    ADD COLUMN security_email_verified BOOLEAN NOT NULL DEFAULT FALSE;
