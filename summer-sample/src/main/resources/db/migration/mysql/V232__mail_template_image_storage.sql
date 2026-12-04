CREATE TABLE summer_mail_template_image_policy (
    id INT PRIMARY KEY,
    repository_id CHAR(36),
    folder VARCHAR(1024) NOT NULL,
    revision BIGINT NOT NULL,
    CONSTRAINT fk_mail_template_image_policy_repo FOREIGN KEY (repository_id) REFERENCES summer_file_repository(id)
);

INSERT INTO summer_mail_template_image_policy (id, repository_id, folder, revision) VALUES (1, NULL, '', 0);

CREATE TABLE summer_mail_template_image (
    id CHAR(36) PRIMARY KEY,
    template_id INT NOT NULL,
    repository_id CHAR(36) NOT NULL,
    object_key VARCHAR(1024) NOT NULL,
    media_type VARCHAR(16) NOT NULL,
    sha256 CHAR(64) NOT NULL,
    CONSTRAINT uq_mail_template_image UNIQUE (template_id, sha256),
    CONSTRAINT fk_mail_template_image_template FOREIGN KEY (template_id) REFERENCES summer_mail_template(id) ON DELETE CASCADE,
    CONSTRAINT fk_mail_template_image_repo FOREIGN KEY (repository_id) REFERENCES summer_file_repository(id)
);
