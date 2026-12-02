-- Historical values are retained for upgrade compatibility. New accounts have no identity role.
ALTER TABLE summer_auth_user MODIFY COLUMN role VARCHAR(32) NULL;
