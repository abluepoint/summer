CREATE TABLE summer_project_file_grant (
    runtime_id VARCHAR(36) NOT NULL,
    project_id VARCHAR(36) NOT NULL,
    enterprise_id VARCHAR(64) NOT NULL,
    repository_id CHAR(36) NOT NULL,
    version BIGINT NOT NULL,
    PRIMARY KEY (runtime_id, project_id),
    CONSTRAINT fk_project_file_repository FOREIGN KEY (repository_id) REFERENCES summer_file_repository(id)
);

CREATE TABLE summer_project_file_member (
    runtime_id VARCHAR(36) NOT NULL,
    project_id VARCHAR(36) NOT NULL,
    username VARCHAR(128) NOT NULL,
    access_level VARCHAR(8) NOT NULL,
    PRIMARY KEY (runtime_id, project_id, username),
    CONSTRAINT fk_project_file_grant FOREIGN KEY (runtime_id, project_id)
        REFERENCES summer_project_file_grant(runtime_id, project_id)
);
