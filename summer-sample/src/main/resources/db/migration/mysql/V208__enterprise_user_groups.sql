CREATE TABLE summer_enterprise_user_group (
    id VARCHAR(64) PRIMARY KEY,
    enterprise_id VARCHAR(64) NOT NULL,
    name VARCHAR(200) NOT NULL,
    description VARCHAR(500) NOT NULL,
    UNIQUE (enterprise_id, name),
    UNIQUE (enterprise_id, id)
);
CREATE TABLE summer_enterprise_group_role (
    group_id VARCHAR(64) NOT NULL,
    role_id VARCHAR(96) NOT NULL,
    PRIMARY KEY (group_id, role_id),
    FOREIGN KEY (group_id) REFERENCES summer_enterprise_user_group(id) ON DELETE CASCADE,
    FOREIGN KEY (role_id) REFERENCES summer_authorization_role(role_id) ON DELETE CASCADE
);
CREATE TABLE summer_enterprise_group_member (
    enterprise_id VARCHAR(64) NOT NULL,
    group_id VARCHAR(64) NOT NULL,
    member_id VARCHAR(64) NOT NULL,
    PRIMARY KEY (group_id, member_id),
    FOREIGN KEY (enterprise_id, group_id) REFERENCES summer_enterprise_user_group(enterprise_id, id) ON DELETE CASCADE,
    FOREIGN KEY (enterprise_id, member_id) REFERENCES summer_enterprise_member(enterprise_id, member_id) ON DELETE CASCADE
);
