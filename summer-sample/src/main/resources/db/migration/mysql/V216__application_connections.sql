CREATE TABLE summer_application_connection (
    application_id VARCHAR(36) NOT NULL PRIMARY KEY,
    enterprise_id VARCHAR(64) NOT NULL,
    name VARCHAR(200) NOT NULL,
    owner_name VARCHAR(200) NOT NULL,
    access_type VARCHAR(20) NOT NULL,
    registered_client_id VARCHAR(100) NOT NULL UNIQUE,
    CONSTRAINT fk_application_connection_client FOREIGN KEY (registered_client_id)
        REFERENCES oauth2_registered_client(id),
    CONSTRAINT ck_application_connection_access CHECK (access_type IN ('USER_LOGIN', 'SERVICE', 'LEGACY'))
);
