ALTER TABLE summer_application_connection ADD COLUMN client_secret_ciphertext VARCHAR(256) NULL;
ALTER TABLE summer_application_connection ADD COLUMN ip_allowlist VARCHAR(4096) NULL;
ALTER TABLE summer_application_connection ADD COLUMN in_app_login_urls VARCHAR(4096) NULL;
ALTER TABLE summer_application_connection ADD COLUMN permissions_configured BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE summer_application_permission (
    application_id VARCHAR(36) NOT NULL,
    permission_domain_key VARCHAR(96) NOT NULL,
    permission_id VARCHAR(96) NOT NULL,
    PRIMARY KEY (application_id, permission_id),
    CHECK (permission_domain_key = 'PLATFORM:platform'),
    FOREIGN KEY (application_id) REFERENCES summer_application_connection(application_id),
    FOREIGN KEY (permission_domain_key, permission_id)
        REFERENCES summer_permission(domain_key, permission_id) ON DELETE CASCADE
);
