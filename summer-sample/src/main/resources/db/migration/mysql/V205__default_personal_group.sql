ALTER TABLE summer_personal_user_group ADD COLUMN default_group BOOLEAN NOT NULL DEFAULT FALSE;

-- Preserve the old role set without making any existing group's other roles global.
SET @migrated_group_id = UUID();
SET @migrated_group_name = IF(
    EXISTS (SELECT 1 FROM summer_personal_user_group WHERE name='默认个人用户组'),
    CONCAT('默认个人用户组（', @migrated_group_id, '）'), '默认个人用户组'
);
INSERT INTO summer_personal_user_group(id,name,description,default_group)
SELECT @migrated_group_id,@migrated_group_name,'承接原有默认个人角色',TRUE
WHERE EXISTS (SELECT 1 FROM summer_personal_role WHERE default_grant=TRUE);

INSERT INTO summer_personal_group_role(group_id,role_id)
SELECT @migrated_group_id,role_id FROM summer_personal_role WHERE default_grant=TRUE;

UPDATE summer_authorization_domain SET revision=revision+1 WHERE domain_key='PLATFORM:platform';
ALTER TABLE summer_personal_role DROP COLUMN default_grant;
