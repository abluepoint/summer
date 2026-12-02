-- Reject conflicting keys before moving any existing values or history.
ALTER TABLE summer_system_parameter
    DROP INDEX uq_summer_parameter_tenant_key,
    ADD CONSTRAINT uq_summer_platform_parameter_key UNIQUE (parameter_key);

START TRANSACTION;

UPDATE summer_system_parameter SET tenant_id = 'platform' WHERE tenant_id <> 'platform';
UPDATE summer_system_parameter_version SET tenant_id = 'platform' WHERE tenant_id <> 'platform';
UPDATE summer_system_parameter_outbox
SET tenant_id = 'platform',
    payload_json = JSON_SET(payload_json, '$.tenantId', 'platform')
WHERE tenant_id <> 'platform';

COMMIT;

ALTER TABLE summer_system_parameter
    ADD CONSTRAINT ck_summer_parameter_platform CHECK (tenant_id = 'platform');
ALTER TABLE summer_system_parameter_version
    ADD CONSTRAINT ck_summer_parameter_version_platform CHECK (tenant_id = 'platform');
ALTER TABLE summer_system_parameter_outbox
    ADD CONSTRAINT ck_summer_parameter_outbox_platform CHECK (tenant_id = 'platform');
