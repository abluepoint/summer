CREATE TABLE summer_identity_document_storage_policy (
    id INT PRIMARY KEY,
    repository_id CHAR(36),
    folder VARCHAR(1024) NOT NULL,
    revision BIGINT NOT NULL,
    CONSTRAINT fk_identity_document_policy_repository FOREIGN KEY (repository_id) REFERENCES summer_file_repository(id)
);

INSERT INTO summer_identity_document_storage_policy (id, repository_id, folder, revision) VALUES (1, NULL, '', 0);

CREATE TABLE summer_personal_identity_verification (
    account_id BIGINT PRIMARY KEY,
    repository_id CHAR(36) NOT NULL,
    portrait_key VARCHAR(1024) NOT NULL,
    emblem_key VARCHAR(1024) NOT NULL,
    submitted_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_personal_identity_verification_account FOREIGN KEY (account_id) REFERENCES summer_auth_user(id),
    CONSTRAINT fk_personal_identity_verification_repository FOREIGN KEY (repository_id) REFERENCES summer_file_repository(id)
);
