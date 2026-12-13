-- Leave historical rows unassigned. The migrating process did not produce them.
ALTER TABLE summer_op_log
    ADD COLUMN service_name VARCHAR(128) NULL,
    ADD COLUMN node_id VARCHAR(255) NULL,
    ADD COLUMN instance_id VARCHAR(36) NULL,
    ADD COLUMN host_name VARCHAR(255) NULL,
    ADD COLUMN server_ip VARCHAR(64) NULL,
    ADD COLUMN server_port INT NULL,
    ADD COLUMN process_id BIGINT NULL,
    ADD COLUMN process_started_at DATETIME(6) NULL,
    ADD INDEX ix_op_log_node_time (node_id, occurred_at DESC),
    ADD INDEX ix_op_log_instance_time (instance_id, occurred_at DESC);
