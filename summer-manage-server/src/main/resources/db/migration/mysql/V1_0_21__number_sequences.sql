-- This high-water mark is committed before publication to Redis. It never tracks consumption.
CREATE TABLE summer_number_sequence (
    kind VARCHAR(8) NOT NULL,
    domain_key VARCHAR(96) NOT NULL,
    resource_type VARCHAR(32) NOT NULL,
    period_key VARCHAR(8) NOT NULL,
    reserved_to BIGINT NOT NULL,
    version BIGINT NOT NULL,
    PRIMARY KEY (kind, domain_key, resource_type, period_key),
    CONSTRAINT ck_number_sequence_bounds CHECK (reserved_to >= 0 AND version >= 0)
) ENGINE=InnoDB;

-- Keep the receipt even when the owning row is deleted or a Redis replica loses increments.
CREATE TABLE summer_number_issue (
    kind VARCHAR(8) NOT NULL,
    domain_key VARCHAR(96) NOT NULL,
    resource_type VARCHAR(32) NOT NULL,
    period_key VARCHAR(8) NOT NULL,
    serial_no BIGINT NOT NULL,
    version BIGINT NOT NULL,
    issued_value VARCHAR(48) NOT NULL,
    resource_id VARCHAR(64) NOT NULL,
    issued_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (kind, domain_key, resource_type, period_key, serial_no),
    CONSTRAINT uk_number_issue_value UNIQUE (kind, domain_key, resource_type, period_key, issued_value),
    CONSTRAINT ck_number_issue_bounds CHECK (serial_no > 0 AND version > 0)
) ENGINE=InnoDB;
