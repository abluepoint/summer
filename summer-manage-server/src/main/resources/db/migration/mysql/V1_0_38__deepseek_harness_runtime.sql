-- Preserve edited drafts, disabled dictionaries and historical snapshots. Publish
-- only the new built-in value over the currently selected snapshot.
INSERT INTO summer_dictionary_item
    (id, tenant_id, dictionary_code, item_value, label, sort_order, enabled, description, ever_published)
SELECT UUID(), t.tenant_id, t.code, 'deepseek_harness', 'DeepSeek Harness', 25, true, '', t.published
FROM summer_dictionary_type t
WHERE t.tenant_id='platform' AND t.code='runtime-provider'
  AND NOT EXISTS (SELECT 1 FROM summer_dictionary_item i
                  WHERE i.tenant_id=t.tenant_id AND i.dictionary_code=t.code AND i.item_value='deepseek_harness');

INSERT INTO summer_dictionary_version
    (version_id, tenant_id, dictionary_code, version_number, status, snapshot_json, created_by, created_at)
SELECT UUID(), t.tenant_id, t.code, latest.n + 1, 'PUBLISHED',
       JSON_ARRAY_APPEND(v.snapshot_json, '$.items', JSON_OBJECT('value','deepseek_harness',
           'label','DeepSeek Harness','sortOrder',25,'description','','enabled',CAST('true' AS JSON))),
       'migration-1.0.38', CURRENT_TIMESTAMP(6)
FROM summer_dictionary_type t
JOIN summer_dictionary_version v ON v.tenant_id=t.tenant_id AND v.dictionary_code=t.code
    AND v.version_number=t.published_version
JOIN (SELECT MAX(version_number) AS n FROM summer_dictionary_version
      WHERE tenant_id='platform' AND dictionary_code='runtime-provider') latest
WHERE t.tenant_id='platform' AND t.code='runtime-provider' AND t.published
  AND JSON_SEARCH(v.snapshot_json, 'one', 'deepseek_harness', NULL, '$.items[*].value') IS NULL;

UPDATE summer_dictionary_type t
LEFT JOIN summer_dictionary_version v ON v.tenant_id=t.tenant_id AND v.dictionary_code=t.code
    AND v.created_by='migration-1.0.38'
SET t.draft_revision=t.draft_revision+1,
    t.published_version=COALESCE(v.version_number,t.published_version),
    t.effective_revision=t.effective_revision+IF(v.version_id IS NULL,0,1)
WHERE t.tenant_id='platform' AND t.code='runtime-provider';
