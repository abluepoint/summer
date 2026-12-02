ALTER TABLE summer_auth_user
    ADD COLUMN profile_nickname VARCHAR(200),
    ADD COLUMN profile_email VARCHAR(200),
    ADD COLUMN profile_region VARCHAR(200),
    ADD COLUMN profile_location VARCHAR(200),
    ADD COLUMN profile_address VARCHAR(200),
    ADD COLUMN profile_bio VARCHAR(200);
