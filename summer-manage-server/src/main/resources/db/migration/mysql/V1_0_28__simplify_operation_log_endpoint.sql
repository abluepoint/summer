-- The three endpoint columns and all existing operation events stay in place.
ALTER TABLE summer_op_log
    DROP INDEX ix_op_log_node_time,
    DROP INDEX ix_op_log_instance_time,
    DROP COLUMN node_id,
    DROP COLUMN instance_id,
    DROP COLUMN host_name,
    DROP COLUMN process_id,
    DROP COLUMN process_started_at,
    ADD INDEX ix_op_log_endpoint_time (service_name, server_ip, server_port, occurred_at DESC);
