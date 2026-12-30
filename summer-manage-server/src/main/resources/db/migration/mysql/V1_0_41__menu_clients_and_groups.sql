-- Group captions are managed separately from menu resources and their grants.
CREATE TABLE summer_menu_group (
    group_id VARCHAR(64) NOT NULL PRIMARY KEY,
    client_code VARCHAR(80) NOT NULL,
    name VARCHAR(80) NOT NULL,
    sort_order INT NOT NULL,
    CONSTRAINT ck_summer_menu_group_order CHECK (sort_order >= 0)
);
CREATE INDEX ix_summer_menu_group_order ON summer_menu_group (client_code, sort_order, group_id);
ALTER TABLE summer_menu_manifest_item ADD COLUMN menu_group_id VARCHAR(64) NULL;
INSERT INTO summer_menu_group (group_id,client_code,name,sort_order) VALUES
    ('accounts','web','账号与组织',10),
    ('services','web','应用与服务',20),
    ('platform','web','平台与系统',30);

-- Publish a new vocabulary from the effective snapshot. Leave previous versions,
-- unrelated draft edits, custom labels and disabled clients untouched.
SET @menu_snapshot = (
    SELECT v.snapshot_json FROM summer_dictionary_type t
    JOIN summer_dictionary_version v ON v.tenant_id=t.tenant_id AND v.dictionary_code=t.code
        AND v.version_number=t.published_version
    WHERE t.tenant_id='platform' AND t.code='menu-client' AND t.published=true
);
SET @web_path = REPLACE(JSON_UNQUOTE(JSON_SEARCH(@menu_snapshot,'one','web',NULL,'$.items[*].value')),'.value','.label');
SET @menu_labels = IF(JSON_UNQUOTE(JSON_EXTRACT(@menu_snapshot,@web_path))='Web 管理端',
    JSON_SET(@menu_snapshot,@web_path,'设置菜单'),@menu_snapshot);
SET @menu_next = IF(JSON_SEARCH(@menu_labels,'one','web-business',NULL,'$.items[*].value') IS NULL,
    JSON_ARRAY_APPEND(@menu_labels,'$.items',JSON_OBJECT('value','web-business','label','业务菜单',
        'sortOrder',10,'description','','enabled',CAST('true' AS JSON))),@menu_labels);
SET @menu_version = (SELECT COALESCE(MAX(version_number),0)+1 FROM summer_dictionary_version
    WHERE tenant_id='platform' AND dictionary_code='menu-client');

UPDATE summer_dictionary_item SET label='设置菜单'
WHERE tenant_id='platform' AND dictionary_code='menu-client' AND item_value='web' AND label='Web 管理端';
INSERT INTO summer_dictionary_item (id,tenant_id,dictionary_code,item_value,label,sort_order,enabled,description,ever_published)
SELECT UUID(),'platform','menu-client','web-business','业务菜单',10,true,'',@menu_next IS NOT NULL
FROM summer_dictionary_type t WHERE t.tenant_id='platform' AND t.code='menu-client'
AND NOT EXISTS (SELECT 1 FROM summer_dictionary_item i WHERE i.tenant_id=t.tenant_id
    AND i.dictionary_code=t.code AND i.item_value='web-business');
INSERT INTO summer_dictionary_version (version_id,tenant_id,dictionary_code,version_number,status,snapshot_json,created_by,created_at)
SELECT UUID(),'platform','menu-client',@menu_version,'PUBLISHED',@menu_next,'migration-1.0.41',CURRENT_TIMESTAMP(6)
WHERE @menu_next IS NOT NULL AND @menu_next<>@menu_snapshot;
UPDATE summer_dictionary_type SET draft_revision=draft_revision+1,
    effective_revision=effective_revision+IF(@menu_next IS NOT NULL AND @menu_next<>@menu_snapshot,1,0),
    published_version=IF(@menu_next IS NOT NULL AND @menu_next<>@menu_snapshot,@menu_version,published_version)
WHERE tenant_id='platform' AND code='menu-client';
