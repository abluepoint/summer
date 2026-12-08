ALTER TABLE summer_agent ADD COLUMN bound_runtime_id LONGTEXT;
ALTER TABLE summer_agent_instance
    ADD COLUMN registration_id VARCHAR(36),
    ADD CONSTRAINT uk_summer_agent_launch UNIQUE (agent_id, registration_id);

-- Existing Agents keep the runtime from their first accepted registration.
UPDATE summer_agent a
JOIN (
    SELECT enterprise_id, agent_id, runtime_id,
           ROW_NUMBER() OVER (PARTITION BY agent_id ORDER BY started_at, instance_id) AS registration_order
    FROM summer_agent_instance
) first_instance ON first_instance.enterprise_id = a.enterprise_id AND first_instance.agent_id = a.agent_id
    AND first_instance.registration_order = 1
SET a.bound_runtime_id = first_instance.runtime_id;

INSERT INTO summer_agent_audit (enterprise_id, agent_id, instance_id, action, principal, request_id, occurred_at)
SELECT i.enterprise_id, i.agent_id, i.instance_id, 'AGENT_INSTANCE_SUPERSEDED', 'system:flyway',
       'migration-1.0.3', CURRENT_TIMESTAMP(6)
FROM summer_agent_instance i
JOIN summer_agent a ON a.enterprise_id = i.enterprise_id AND a.agent_id = i.agent_id
WHERE i.status = 'ACTIVE' AND BINARY i.runtime_id <> BINARY a.bound_runtime_id;

UPDATE summer_agent_instance i
JOIN summer_agent a ON a.enterprise_id = i.enterprise_id AND a.agent_id = i.agent_id
SET i.status = 'SUPERSEDED', i.version = i.version + 1
WHERE i.status = 'ACTIVE' AND BINARY i.runtime_id <> BINARY a.bound_runtime_id;
