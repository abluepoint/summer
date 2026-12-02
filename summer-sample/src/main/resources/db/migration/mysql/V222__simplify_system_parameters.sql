-- Historical parameter versions keep their values and revisions.
UPDATE summer_system_parameter_version
SET snapshot_json = JSON_REMOVE(snapshot_json, '$.required', '$.publicValue', '$.min', '$.max');

-- Dictionary overrides share these tables and retain their existing behavior.
DELETE revision
FROM summer_configuration_override_revision revision
JOIN summer_configuration_override parameter_override ON parameter_override.id = revision.override_id
WHERE parameter_override.resource = 'system-parameters';

DELETE FROM summer_configuration_override WHERE resource = 'system-parameters';

ALTER TABLE summer_system_parameter
    DROP COLUMN required_flag,
    DROP COLUMN public_flag,
    DROP COLUMN min_value,
    DROP COLUMN max_value;
