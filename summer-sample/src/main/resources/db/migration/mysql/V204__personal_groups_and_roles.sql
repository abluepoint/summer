CREATE TABLE summer_personal_role (
    role_id VARCHAR(96) PRIMARY KEY,
    default_grant BOOLEAN NOT NULL DEFAULT FALSE,
    FOREIGN KEY (role_id) REFERENCES summer_authorization_role(role_id) ON DELETE CASCADE
);
CREATE TABLE summer_personal_user_group (
    id VARCHAR(64) PRIMARY KEY,
    name VARCHAR(200) NOT NULL UNIQUE,
    description VARCHAR(500) NOT NULL DEFAULT ''
);
CREATE TABLE summer_personal_group_role (
    group_id VARCHAR(64) NOT NULL,
    role_id VARCHAR(96) NOT NULL,
    PRIMARY KEY (group_id, role_id),
    FOREIGN KEY (group_id) REFERENCES summer_personal_user_group(id) ON DELETE CASCADE,
    FOREIGN KEY (role_id) REFERENCES summer_personal_role(role_id) ON DELETE CASCADE
);
