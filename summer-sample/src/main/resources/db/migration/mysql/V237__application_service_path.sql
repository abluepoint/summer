ALTER TABLE summer_application_connection
    ADD COLUMN service_path VARCHAR(70) NULL;

ALTER TABLE summer_application_connection
    ADD CONSTRAINT uk_application_service_path UNIQUE (service_path);
