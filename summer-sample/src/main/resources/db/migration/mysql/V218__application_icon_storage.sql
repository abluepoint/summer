CREATE TABLE summer_application_icon_storage_policy (
    id INT PRIMARY KEY,
    repository_id CHAR(36),
    folder VARCHAR(1024) NOT NULL,
    revision BIGINT NOT NULL,
    CONSTRAINT fk_application_icon_policy_repository FOREIGN KEY (repository_id) REFERENCES summer_file_repository(id)
);

INSERT INTO summer_application_icon_storage_policy (id, repository_id, folder, revision) VALUES (1, NULL, '', 0);

ALTER TABLE summer_application_connection ADD COLUMN icon_repository_id CHAR(36);
ALTER TABLE summer_application_connection ADD COLUMN icon_key VARCHAR(1024);
ALTER TABLE summer_application_connection
    ADD CONSTRAINT fk_application_icon_repository FOREIGN KEY (icon_repository_id) REFERENCES summer_file_repository(id);
ALTER TABLE summer_application_connection
    ADD CONSTRAINT ck_application_icon_location CHECK (
        (icon_repository_id IS NULL AND icon_key IS NULL)
        OR (icon_repository_id IS NOT NULL AND icon_key IS NOT NULL AND icon_png IS NULL)
    );
