CREATE TABLE summer_rathole_server (
    id CHAR(36) PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    listen_address VARCHAR(255) NOT NULL,
    remote_url VARCHAR(512) NOT NULL,
    enabled BOOLEAN NOT NULL,
    deploy_digest CHAR(64) NOT NULL UNIQUE,
    version BIGINT NOT NULL,
    last_poll_at TIMESTAMP(6) NULL
);

CREATE TABLE summer_rathole_client (
    id CHAR(36) PRIMARY KEY,
    server_id CHAR(36) NOT NULL,
    name VARCHAR(100) NOT NULL,
    local_address VARCHAR(255) NOT NULL,
    protocol VARCHAR(3) NOT NULL,
    deploy_digest CHAR(64) NOT NULL UNIQUE,
    state VARCHAR(16) NOT NULL,
    request_nonce CHAR(36),
    expires_at TIMESTAMP(6) NULL,
    forward_port INT,
    forward_host VARCHAR(64),
    reviewed_by VARCHAR(255),
    reviewed_at TIMESTAMP(6) NULL,
    version BIGINT NOT NULL,
    last_poll_at TIMESTAMP(6) NULL,
    CONSTRAINT fk_rathole_client_server FOREIGN KEY (server_id) REFERENCES summer_rathole_server(id),
    CONSTRAINT uq_rathole_forward_port UNIQUE (server_id, forward_port)
);
