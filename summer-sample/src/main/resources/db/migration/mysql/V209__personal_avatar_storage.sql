CREATE TABLE summer_avatar_storage_policy (
    id INT PRIMARY KEY,
    repository_id CHAR(36),
    folder VARCHAR(1024) NOT NULL,
    revision BIGINT NOT NULL,
    CONSTRAINT fk_avatar_storage_repository FOREIGN KEY (repository_id) REFERENCES summer_file_repository(id)
);

INSERT INTO summer_avatar_storage_policy (id, repository_id, folder, revision) VALUES (1, NULL, '', 0);

ALTER TABLE summer_auth_user
    ADD COLUMN avatar_repository_id CHAR(36),
    ADD COLUMN avatar_key VARCHAR(1024);
