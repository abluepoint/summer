CREATE TABLE summer_system_logo_storage_policy (
    id INT PRIMARY KEY,
    repository_id CHAR(36),
    folder VARCHAR(1024) NOT NULL,
    revision BIGINT NOT NULL,
    CONSTRAINT fk_system_logo_policy_repository FOREIGN KEY (repository_id) REFERENCES summer_file_repository(id)
);

INSERT INTO summer_system_logo_storage_policy (id, repository_id, folder, revision) VALUES (1, NULL, '', 0);

CREATE TABLE summer_system_settings (
    id INT PRIMARY KEY,
    name VARCHAR(64) NOT NULL,
    filing_information VARCHAR(200) NOT NULL,
    logo_repository_id CHAR(36),
    logo_key VARCHAR(1024),
    revision BIGINT NOT NULL,
    CONSTRAINT fk_system_logo_repository FOREIGN KEY (logo_repository_id) REFERENCES summer_file_repository(id),
    CONSTRAINT ck_system_logo_location CHECK ((logo_repository_id IS NULL) = (logo_key IS NULL))
);

INSERT INTO summer_system_settings (id, name, filing_information, revision) VALUES (1, 'Summer UI', '', 0);
