-- Reserved platform vocabularies. Fail on a code collision instead of overwriting a custom dictionary.
INSERT INTO summer_dictionary_type (id,tenant_id,code,name,published,public_readable,enabled,published_version,draft_revision,effective_revision)
VALUES
(UUID(),'platform','scope-preset','数据范围',true,true,true,1,1,1),
(UUID(),'platform','task-status','计划任务状态',true,true,true,1,1,1),
(UUID(),'platform','execution-status','任务执行状态',true,true,true,1,1,1),
(UUID(),'platform','plugin-status','插件状态',true,true,true,1,1,1),
(UUID(),'platform','session-status','会话状态',true,true,true,1,1,1),
(UUID(),'platform','rotation-status','密钥轮换状态',true,true,true,1,1,1),
(UUID(),'platform','pairing-status','配对状态',true,true,true,1,1,1),
(UUID(),'platform','profile-gender','个人性别',true,true,true,1,1,1),
(UUID(),'platform','business-status','业务状态',true,true,true,1,1,1),
(UUID(),'platform','operation-result','操作结果',true,true,true,1,1,1),
(UUID(),'platform','mail-delivery','邮件发送结果',true,true,true,1,1,1),
(UUID(),'platform','identity-status','实名认证状态',true,true,true,1,1,1),
(UUID(),'platform','permission-kind','权限类型',true,true,true,1,1,1),
(UUID(),'platform','permission-access','权限访问方式',true,true,true,1,1,1),
(UUID(),'platform','runtime-provider','运行时类型',true,true,true,1,1,1),
(UUID(),'platform','runtime-status','运行时状态',true,true,true,1,1,1),
(UUID(),'platform','repository-type','文件库类型',true,true,true,1,1,1);

INSERT INTO summer_dictionary_item (id,tenant_id,dictionary_code,item_value,label,sort_order,enabled,description,ever_published)
VALUES
(UUID(),'platform','scope-preset','self','本人',10,true,'',true),
(UUID(),'platform','scope-preset','tenant_all','当前租户全部',20,true,'',true),
(UUID(),'platform','scope-preset','department','本部门（当前租户全部有效任职）',30,true,'',true),
(UUID(),'platform','scope-preset','department_and_descendants','本部门及下级部门（当前租户）',40,true,'',true),
(UUID(),'platform','scope-preset','platform_all_departments','全部平台部门',50,true,'',true),
(UUID(),'platform','scope-preset','platform_primary_subtree','本人平台主部门及下级',60,true,'',true),
(UUID(),'platform','scope-preset','platform_specified_subtrees','指定平台部门及下级',70,true,'',true),
(UUID(),'platform','task-status','active','启用',10,true,'',true),
(UUID(),'platform','task-status','paused','已暂停',20,true,'',true),
(UUID(),'platform','execution-status','running','执行中',10,true,'',true),
(UUID(),'platform','execution-status','success','成功',20,true,'',true),
(UUID(),'platform','execution-status','failed','失败',30,true,'',true),
(UUID(),'platform','plugin-status','registered','已注册',10,true,'',true),
(UUID(),'platform','plugin-status','enabled','启用',20,true,'',true),
(UUID(),'platform','plugin-status','disabled','停用',30,true,'',true),
(UUID(),'platform','plugin-status','incompatible','不兼容',40,true,'',true),
(UUID(),'platform','session-status','active','有效',10,true,'',true),
(UUID(),'platform','session-status','revoked','已撤销',20,true,'',true),
(UUID(),'platform','rotation-status','scheduled','已计划',10,true,'',true),
(UUID(),'platform','rotation-status','running','执行中',20,true,'',true),
(UUID(),'platform','rotation-status','succeeded','成功',30,true,'',true),
(UUID(),'platform','rotation-status','failed','失败',40,true,'',true),
(UUID(),'platform','pairing-status','waiting','等待提交',10,true,'',true),
(UUID(),'platform','pairing-status','pending','待审核',20,true,'',true),
(UUID(),'platform','pairing-status','approved','已配对',30,true,'',true),
(UUID(),'platform','pairing-status','rejected','已拒绝',40,true,'',true),
(UUID(),'platform','pairing-status','revoked','已撤销',50,true,'',true),
(UUID(),'platform','pairing-status','expired','已过期',60,true,'',true),
(UUID(),'platform','pairing-status','disabled','已禁用',70,true,'',true),
(UUID(),'platform','pairing-status','deleted','已删除',80,true,'',true),
(UUID(),'platform','profile-gender','male','男',10,true,'',true),
(UUID(),'platform','profile-gender','female','女',20,true,'',true),
(UUID(),'platform','profile-gender','other','其他',30,true,'',true),
(UUID(),'platform','business-status','active','启用',10,true,'',true),
(UUID(),'platform','business-status','disabled','停用',20,true,'',true),
(UUID(),'platform','business-status','inactive','停用',30,true,'',true),
(UUID(),'platform','business-status','frozen','已冻结',40,true,'',true),
(UUID(),'platform','business-status','rejected','已驳回',50,true,'',true),
(UUID(),'platform','operation-result','success','成功',10,true,'',true),
(UUID(),'platform','operation-result','failure','失败',20,true,'',true),
(UUID(),'platform','mail-delivery','accepted','SMTP 已接收',10,true,'',true),
(UUID(),'platform','mail-delivery','failed','发送失败',20,true,'',true),
(UUID(),'platform','mail-delivery','unconfirmed','结果未确认',30,true,'',true),
(UUID(),'platform','identity-status','not_submitted','未提交',10,true,'',true),
(UUID(),'platform','identity-status','pending','待审核',20,true,'',true),
(UUID(),'platform','identity-status','approved','已认证',30,true,'',true),
(UUID(),'platform','identity-status','rejected','已退回',40,true,'',true),
(UUID(),'platform','permission-kind','business','权限',10,true,'',true),
(UUID(),'platform','permission-kind','data','数据范围',20,true,'',true),
(UUID(),'platform','permission-access','authorized','授权访问',10,true,'',true),
(UUID(),'platform','permission-access','authenticated','登录访问',20,true,'',true),
(UUID(),'platform','permission-access','public','公开访问',30,true,'',true),
(UUID(),'platform','runtime-provider','codex_app_server','Codex App Server',10,true,'',true),
(UUID(),'platform','runtime-provider','claude_agent_sdk','Claude Agent SDK',20,true,'',true),
(UUID(),'platform','runtime-provider','other','其他',30,true,'',true),
(UUID(),'platform','runtime-status','online','在线',10,true,'',true),
(UUID(),'platform','runtime-status','offline','离线',20,true,'',true),
(UUID(),'platform','runtime-status','waiting','待接入',30,true,'',true),
(UUID(),'platform','runtime-status','disabled','已停用',40,true,'',true),
(UUID(),'platform','repository-type','local','本地文件',10,true,'',true),
(UUID(),'platform','repository-type','s3','S3',20,true,'',true);

INSERT INTO summer_dictionary_group (id,tenant_id,dictionary_code,code,name,enabled,ever_published)
VALUES
(UUID(),'platform','scope-preset','tenant-scope','租户数据范围',true,true),
(UUID(),'platform','scope-preset','platform-scope','平台数据范围',true,true),
(UUID(),'platform','business-status','activation','启停状态',true,true),
(UUID(),'platform','business-status','parameter','参数状态',true,true),
(UUID(),'platform','business-status','enterprise','企业状态',true,true);

INSERT INTO summer_dictionary_group_member (id,tenant_id,dictionary_code,group_id,item_id,sort_order)
SELECT UUID(),'platform',g.dictionary_code,g.id,i.id,m.sort_order
FROM (
    SELECT 'scope-preset' AS dict_code, 'tenant-scope' AS group_code, 'self' AS item_value, 1 AS sort_order
    UNION ALL SELECT 'scope-preset' AS dict_code, 'tenant-scope' AS group_code, 'tenant_all' AS item_value, 2 AS sort_order
    UNION ALL SELECT 'scope-preset' AS dict_code, 'tenant-scope' AS group_code, 'department' AS item_value, 3 AS sort_order
    UNION ALL SELECT 'scope-preset' AS dict_code, 'tenant-scope' AS group_code, 'department_and_descendants' AS item_value, 4 AS sort_order
    UNION ALL SELECT 'scope-preset' AS dict_code, 'platform-scope' AS group_code, 'self' AS item_value, 1 AS sort_order
    UNION ALL SELECT 'scope-preset' AS dict_code, 'platform-scope' AS group_code, 'tenant_all' AS item_value, 2 AS sort_order
    UNION ALL SELECT 'scope-preset' AS dict_code, 'platform-scope' AS group_code, 'department' AS item_value, 3 AS sort_order
    UNION ALL SELECT 'scope-preset' AS dict_code, 'platform-scope' AS group_code, 'department_and_descendants' AS item_value, 4 AS sort_order
    UNION ALL SELECT 'scope-preset' AS dict_code, 'platform-scope' AS group_code, 'platform_all_departments' AS item_value, 5 AS sort_order
    UNION ALL SELECT 'scope-preset' AS dict_code, 'platform-scope' AS group_code, 'platform_primary_subtree' AS item_value, 6 AS sort_order
    UNION ALL SELECT 'scope-preset' AS dict_code, 'platform-scope' AS group_code, 'platform_specified_subtrees' AS item_value, 7 AS sort_order
    UNION ALL SELECT 'business-status' AS dict_code, 'activation' AS group_code, 'active' AS item_value, 1 AS sort_order
    UNION ALL SELECT 'business-status' AS dict_code, 'activation' AS group_code, 'disabled' AS item_value, 2 AS sort_order
    UNION ALL SELECT 'business-status' AS dict_code, 'parameter' AS group_code, 'active' AS item_value, 1 AS sort_order
    UNION ALL SELECT 'business-status' AS dict_code, 'parameter' AS group_code, 'inactive' AS item_value, 2 AS sort_order
    UNION ALL SELECT 'business-status' AS dict_code, 'enterprise' AS group_code, 'active' AS item_value, 1 AS sort_order
    UNION ALL SELECT 'business-status' AS dict_code, 'enterprise' AS group_code, 'disabled' AS item_value, 2 AS sort_order
    UNION ALL SELECT 'business-status' AS dict_code, 'enterprise' AS group_code, 'frozen' AS item_value, 3 AS sort_order
    UNION ALL SELECT 'business-status' AS dict_code, 'enterprise' AS group_code, 'rejected' AS item_value, 4 AS sort_order
) m
JOIN summer_dictionary_group g ON g.dictionary_code=m.dict_code AND g.code=m.group_code
JOIN summer_dictionary_item i ON i.dictionary_code=g.dictionary_code AND i.item_value=m.item_value;

-- Produce the initial published snapshots from the same item and group rows as the editor.
INSERT INTO summer_dictionary_version (version_id,tenant_id,dictionary_code,version_number,status,snapshot_json,created_by,created_at)
WITH ordered_items AS (
    SELECT dictionary_code, sort_order,
        JSON_ARRAYAGG(JSON_OBJECT('value',item_value,'label',label,'sortOrder',sort_order,
            'description','','enabled',CAST('true' AS JSON))) OVER (
            PARTITION BY dictionary_code ORDER BY sort_order ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING
        ) AS entries
    FROM summer_dictionary_item WHERE dictionary_code IN (
        'scope-preset',
        'task-status',
        'execution-status',
        'plugin-status',
        'session-status',
        'rotation-status',
        'pairing-status',
        'profile-gender',
        'business-status',
        'operation-result',
        'mail-delivery',
        'identity-status',
        'permission-kind',
        'permission-access',
        'runtime-provider',
        'runtime-status',
        'repository-type'
    )
), members AS (
    SELECT m.group_id, m.sort_order, JSON_ARRAYAGG(i.item_value) OVER (
        PARTITION BY m.group_id ORDER BY m.sort_order ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING
    ) AS ordered_values
    FROM summer_dictionary_group_member m JOIN summer_dictionary_item i ON m.item_id=i.id
    WHERE m.dictionary_code IN ('business-status','scope-preset')
), snapshot_groups AS (
    SELECT g.dictionary_code, JSON_ARRAYAGG(JSON_OBJECT('id',g.id,'code',g.code,'name',g.name,
        'enabled',CAST('true' AS JSON),'memberValues',CAST(m.ordered_values AS JSON))) AS entries
    FROM summer_dictionary_group g JOIN members m ON g.id=m.group_id AND m.sort_order=1
    GROUP BY g.dictionary_code
)
SELECT UUID(),'platform',t.code,1,'PUBLISHED',
    JSON_OBJECT('name',t.name,'enabled',CAST('true' AS JSON),'publicReadable',CAST('true' AS JSON),
        'formatVersion',2,'groups',CAST(COALESCE(g.entries,'[]') AS JSON),'items',CAST(i.entries AS JSON)),
    'migration-1.0.19',CURRENT_TIMESTAMP(6)
FROM summer_dictionary_type t JOIN ordered_items i ON t.code=i.dictionary_code AND i.sort_order=10
LEFT JOIN snapshot_groups g ON t.code=g.dictionary_code;
