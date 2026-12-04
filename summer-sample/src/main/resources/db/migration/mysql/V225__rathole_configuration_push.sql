ALTER TABLE summer_rathole_server ADD COLUMN management_url VARCHAR(512);
ALTER TABLE summer_rathole_server ADD COLUMN management_secret VARCHAR(256);
ALTER TABLE summer_rathole_server ADD COLUMN delivery_revision BIGINT NOT NULL DEFAULT 0;
ALTER TABLE summer_rathole_server ADD COLUMN delivery_error VARCHAR(32);

ALTER TABLE summer_rathole_client ADD COLUMN management_url VARCHAR(512);
ALTER TABLE summer_rathole_client ADD COLUMN management_secret VARCHAR(256);
ALTER TABLE summer_rathole_client ADD COLUMN delivery_revision BIGINT NOT NULL DEFAULT 0;
ALTER TABLE summer_rathole_client ADD COLUMN delivery_error VARCHAR(32);

CREATE TABLE summer_rathole_revision (
    id INT PRIMARY KEY,
    revision BIGINT NOT NULL
);

INSERT INTO summer_rathole_revision(id, revision) VALUES (1, 1);
