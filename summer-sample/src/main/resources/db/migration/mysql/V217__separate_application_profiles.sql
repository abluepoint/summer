ALTER TABLE summer_application_connection MODIFY COLUMN registered_client_id VARCHAR(100) NULL;
ALTER TABLE summer_application_connection MODIFY COLUMN access_type VARCHAR(20) NULL;
ALTER TABLE summer_application_connection ADD COLUMN description VARCHAR(200) NOT NULL DEFAULT '';
ALTER TABLE summer_application_connection ADD COLUMN icon_png MEDIUMBLOB NULL;
ALTER TABLE summer_application_connection ADD COLUMN profile_version BIGINT NOT NULL DEFAULT 1;
ALTER TABLE summer_application_connection ADD CONSTRAINT ck_application_connection_pair CHECK (
    (registered_client_id IS NULL AND access_type IS NULL) OR
    (registered_client_id IS NOT NULL AND access_type IS NOT NULL)
);
