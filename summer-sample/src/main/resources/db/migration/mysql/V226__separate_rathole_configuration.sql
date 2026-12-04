ALTER TABLE summer_rathole_server MODIFY COLUMN listen_address VARCHAR(255) NULL;
ALTER TABLE summer_rathole_server MODIFY COLUMN remote_url VARCHAR(512) NULL;
ALTER TABLE summer_rathole_client MODIFY COLUMN server_id CHAR(36) NULL;
ALTER TABLE summer_rathole_client MODIFY COLUMN local_address VARCHAR(255) NULL;
ALTER TABLE summer_rathole_client MODIFY COLUMN protocol VARCHAR(3) NULL;
