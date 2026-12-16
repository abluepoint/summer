-- Keep the sample CRUD records independent from customer identity.
-- Existing tenant IDs, including deleted customers and historical references, are immutable.
RENAME TABLE summer_customer TO summer_sample_customer;

CREATE TABLE summer_customer (
    customer_id VARCHAR(64) NOT NULL PRIMARY KEY,
    customer_type VARCHAR(16) NOT NULL,
    personal_account_id BIGINT NULL,
    enterprise_id VARCHAR(64) NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_customer_person UNIQUE (personal_account_id),
    CONSTRAINT uk_customer_enterprise UNIQUE (enterprise_id),
    CONSTRAINT fk_customer_person FOREIGN KEY (personal_account_id) REFERENCES summer_auth_user(id),
    CONSTRAINT fk_customer_enterprise FOREIGN KEY (enterprise_id) REFERENCES summer_enterprise(enterprise_id),
    CONSTRAINT ck_customer_owner CHECK (
        (customer_type='PERSONAL' AND personal_account_id IS NOT NULL AND enterprise_id IS NULL)
        OR (customer_type='ENTERPRISE' AND enterprise_id IS NOT NULL AND personal_account_id IS NULL)
    )
);

CREATE TABLE summer_tenant (
    tenant_id VARCHAR(64) NOT NULL PRIMARY KEY,
    customer_id VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_tenant_customer UNIQUE (customer_id),
    CONSTRAINT fk_tenant_customer FOREIGN KEY (customer_id) REFERENCES summer_customer(customer_id)
);

-- The former customerId claim used enterprise_id too. Keep both published values on upgrade.
-- For new customers the directory generates distinct IDs. Company status still gates tenant access.
START TRANSACTION;
INSERT INTO summer_customer(customer_id,customer_type,personal_account_id,enterprise_id,created_at)
SELECT enterprise_id, IF(personal_account_id IS NULL,'ENTERPRISE','PERSONAL'),personal_account_id,
       IF(personal_account_id IS NULL,enterprise_id,NULL),created_at FROM summer_enterprise;
INSERT INTO summer_tenant(tenant_id,customer_id,status,created_at)
SELECT enterprise_id,enterprise_id,IF(personal_account_id IS NULL,'ACTIVE',status),created_at FROM summer_enterprise;

-- Keep the complete historical personal rows, including their numeric keys, in the existing journal.
INSERT INTO summer_directory_journal(enterprise_id,namespace,operation_key,resource_id,payload,created_at,updated_at)
SELECT enterprise_id,'personal.registration.archive','customer-tenant-split',enterprise_id,
       JSON_OBJECT(
           'id',id,
           'enterprise_id',enterprise_id,
           'name',name,
           'code',code,
           'status',status,
           'created_at',created_at,
           'updated_at',updated_at,
           'review_status',review_status,
           'version',version,
           'credit_code',credit_code,
           'registration_number',registration_number,
           'legal_representative',legal_representative,
           'enterprise_type',enterprise_type,
           'established_on',established_on,
           'registered_capital',registered_capital,
           'approved_on',approved_on,
           'registration_authority',registration_authority,
           'registration_status',registration_status,
           'province',province,
           'city',city,
           'district',district,
           'address',address,
           'personal_account_id',personal_account_id
       ),created_at,updated_at FROM summer_enterprise WHERE personal_account_id IS NOT NULL;
DELETE e FROM summer_enterprise e
JOIN summer_customer c ON c.personal_account_id=e.personal_account_id AND c.customer_type='PERSONAL'
JOIN summer_tenant t ON t.customer_id=c.customer_id AND t.tenant_id=e.enterprise_id;
COMMIT;

ALTER TABLE summer_enterprise DROP FOREIGN KEY fk_customer_account,
    DROP INDEX uk_customer_account, DROP COLUMN personal_account_id;

-- MySQL requires rebuilding functional indexes when a referenced column is renamed.
ALTER TABLE summer_authorization_capability DROP INDEX uk_summer_authorization_capability_owner_code;
ALTER TABLE summer_agent_runtime_connection RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_agent_runtime_group RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_agent_runtime_member RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_application_connection RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_authorization_audit RENAME COLUMN enterprise_id TO domain_key;
ALTER TABLE summer_authorization_capability RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_authorization_change_outbox RENAME COLUMN enterprise_id TO domain_key;
ALTER TABLE summer_authorization_role RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_authorization_user_binding RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_data_scope_binding RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_data_scope_policy RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_data_scope_policy_audit RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_directory_journal RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_enterprise_group_member RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_enterprise_member RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_enterprise_user_group RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_execution_project RENAME COLUMN enterprise TO tenant_id;
ALTER TABLE summer_organization_context RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_organization_membership RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_organization_unit RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_project_file_grant RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_realtime_message RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_system_message RENAME COLUMN agent_enterprise_id TO agent_tenant_id;
ALTER TABLE summer_task_definition RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_task_execution RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_task_progress_event RENAME COLUMN enterprise_id TO tenant_id;
ALTER TABLE summer_task_trigger_receipt RENAME COLUMN enterprise_id TO tenant_id;

CREATE UNIQUE INDEX uk_summer_authorization_capability_owner_code
    ON summer_authorization_capability (scope, (COALESCE(tenant_id, '')), code);
RENAME TABLE summer_enterprise_member TO summer_tenant_member;

-- All registered tenant-owned business data has an explicit tenant reference.
ALTER TABLE summer_agent_runtime_connection ADD CONSTRAINT fk_agent_runtime_connection_tenant
    FOREIGN KEY (tenant_id) REFERENCES summer_tenant(tenant_id);
ALTER TABLE summer_application_connection ADD CONSTRAINT fk_application_connection_tenant
    FOREIGN KEY (tenant_id) REFERENCES summer_tenant(tenant_id);
ALTER TABLE summer_execution_project ADD CONSTRAINT fk_execution_project_tenant
    FOREIGN KEY (tenant_id) REFERENCES summer_tenant(tenant_id);
ALTER TABLE summer_project_file_grant ADD CONSTRAINT fk_project_file_grant_tenant
    FOREIGN KEY (tenant_id) REFERENCES summer_tenant(tenant_id);
ALTER TABLE summer_realtime_message ADD CONSTRAINT fk_realtime_message_tenant
    FOREIGN KEY (tenant_id) REFERENCES summer_tenant(tenant_id);
ALTER TABLE summer_task_definition ADD CONSTRAINT fk_task_definition_tenant
    FOREIGN KEY (tenant_id) REFERENCES summer_tenant(tenant_id);
ALTER TABLE summer_task_execution ADD CONSTRAINT fk_task_execution_tenant
    FOREIGN KEY (tenant_id) REFERENCES summer_tenant(tenant_id);
ALTER TABLE summer_task_progress_event ADD CONSTRAINT fk_task_progress_event_tenant
    FOREIGN KEY (tenant_id) REFERENCES summer_tenant(tenant_id);
ALTER TABLE summer_task_trigger_receipt ADD CONSTRAINT fk_task_trigger_receipt_tenant
    FOREIGN KEY (tenant_id) REFERENCES summer_tenant(tenant_id);
ALTER TABLE summer_tenant_member ADD CONSTRAINT fk_tenant_member_tenant
    FOREIGN KEY (tenant_id) REFERENCES summer_tenant(tenant_id);
ALTER TABLE summer_enterprise_user_group ADD CONSTRAINT fk_enterprise_user_group_tenant
    FOREIGN KEY (tenant_id) REFERENCES summer_tenant(tenant_id);
ALTER TABLE summer_organization_unit ADD CONSTRAINT fk_organization_unit_tenant
    FOREIGN KEY (tenant_id) REFERENCES summer_tenant(tenant_id);
ALTER TABLE summer_organization_membership ADD CONSTRAINT fk_organization_membership_tenant
    FOREIGN KEY (tenant_id) REFERENCES summer_tenant(tenant_id);
ALTER TABLE summer_organization_context ADD CONSTRAINT fk_organization_context_tenant
    FOREIGN KEY (tenant_id) REFERENCES summer_tenant(tenant_id);
ALTER TABLE summer_directory_journal ADD CONSTRAINT fk_directory_journal_tenant
    FOREIGN KEY (tenant_id) REFERENCES summer_tenant(tenant_id);
ALTER TABLE summer_system_message ADD CONSTRAINT fk_system_message_tenant
    FOREIGN KEY (agent_tenant_id) REFERENCES summer_tenant(tenant_id);

-- Only the namespace changes. Role IDs, permission IDs, versions, grant sets, resource
-- identities and the JSON of already-issued receipts and event payloads stay unchanged.
-- MySQL has immediate checks and a self-referencing permission group key. Update both
-- sides in one transaction on the migration connection, and validate before commit.
ALTER TABLE summer_role_platform_permission DROP CHECK ck_catalog_grant_tenant;
SET @saved_fk_checks = @@SESSION.foreign_key_checks;
SET SESSION foreign_key_checks = 0;
START TRANSACTION;
UPDATE summer_application_record SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_authorization_audit SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_authorization_bridge_enrollment SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_authorization_change_outbox SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_authorization_cutover SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_authorization_domain SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_authorization_installation SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_authorization_migration_snapshot SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_authorization_mode_recovery SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_authorization_writer_fence SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_menu_domain_layout SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_number_issue SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_number_sequence SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_permission SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_permission_bootstrap SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_permission_data_interface SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_permission_data_scope SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_permission_group SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_permission_identity SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_permission_mutation SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_permission_resource SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_permission_resource_control SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_permission_role SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_permission_selected_department SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_permission_user SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_permission_user_role SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_role_permission SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';
UPDATE summer_role_platform_permission SET domain_key=CONCAT('TENANT:',SUBSTRING(domain_key,12)) WHERE domain_key LIKE 'ENTERPRISE:%';

UPDATE summer_authorization_capability SET scope='TENANT' WHERE scope='ENTERPRISE';
UPDATE summer_authorization_role SET code=CONCAT('TENANT:',SUBSTRING(code,12)) WHERE code LIKE 'ENTERPRISE:%';
UPDATE summer_interface_resource SET domain_kind='TENANT' WHERE domain_kind='ENTERPRISE';

-- Fail on any unmapped parent instead of committing a partial domain conversion.
CREATE TEMPORARY TABLE tenant_grant_integrity (missing INT NOT NULL CHECK (missing=0));
INSERT INTO tenant_grant_integrity SELECT EXISTS(SELECT 1 FROM summer_application_permission x
    WHERE x.permission_domain_key IS NOT NULL AND x.permission_id IS NOT NULL
    AND NOT EXISTS(SELECT 1 FROM summer_permission p WHERE p.domain_key=x.permission_domain_key AND p.permission_id=x.permission_id));
INSERT INTO tenant_grant_integrity SELECT EXISTS(SELECT 1 FROM summer_permission x
    WHERE x.domain_key IS NOT NULL AND x.group_id IS NOT NULL
    AND NOT EXISTS(SELECT 1 FROM summer_permission_group p WHERE p.domain_key=x.domain_key AND p.group_id=x.group_id));
INSERT INTO tenant_grant_integrity SELECT EXISTS(SELECT 1 FROM summer_permission x
    WHERE x.domain_key IS NOT NULL AND x.permission_id IS NOT NULL AND x.code IS NOT NULL AND x.type IS NOT NULL
    AND NOT EXISTS(SELECT 1 FROM summer_permission_identity p WHERE p.domain_key=x.domain_key AND p.permission_id=x.permission_id AND p.code=x.code AND p.type=x.type));
INSERT INTO tenant_grant_integrity SELECT EXISTS(SELECT 1 FROM summer_permission_data_interface x
    WHERE x.domain_key IS NOT NULL AND x.permission_id IS NOT NULL
    AND NOT EXISTS(SELECT 1 FROM summer_permission_data_scope p WHERE p.domain_key=x.domain_key AND p.permission_id=x.permission_id));
INSERT INTO tenant_grant_integrity SELECT EXISTS(SELECT 1 FROM summer_permission_data_interface x
    WHERE x.domain_key IS NOT NULL AND x.interface_permission_id IS NOT NULL
    AND NOT EXISTS(SELECT 1 FROM summer_permission p WHERE p.domain_key=x.domain_key AND p.permission_id=x.interface_permission_id));
INSERT INTO tenant_grant_integrity SELECT EXISTS(SELECT 1 FROM summer_permission_data_scope x
    WHERE x.domain_key IS NOT NULL AND x.permission_id IS NOT NULL
    AND NOT EXISTS(SELECT 1 FROM summer_permission p WHERE p.domain_key=x.domain_key AND p.permission_id=x.permission_id));
INSERT INTO tenant_grant_integrity SELECT EXISTS(SELECT 1 FROM summer_permission_group x
    WHERE x.domain_key IS NOT NULL AND x.parent_group_id IS NOT NULL
    AND NOT EXISTS(SELECT 1 FROM summer_permission_group p WHERE p.domain_key=x.domain_key AND p.group_id=x.parent_group_id));
INSERT INTO tenant_grant_integrity SELECT EXISTS(SELECT 1 FROM summer_permission_resource x
    WHERE x.domain_key IS NOT NULL AND x.permission_id IS NOT NULL
    AND NOT EXISTS(SELECT 1 FROM summer_permission p WHERE p.domain_key=x.domain_key AND p.permission_id=x.permission_id));
INSERT INTO tenant_grant_integrity SELECT EXISTS(SELECT 1 FROM summer_permission_selected_department x
    WHERE x.domain_key IS NOT NULL AND x.permission_id IS NOT NULL
    AND NOT EXISTS(SELECT 1 FROM summer_permission_data_scope p WHERE p.domain_key=x.domain_key AND p.permission_id=x.permission_id));
INSERT INTO tenant_grant_integrity SELECT EXISTS(SELECT 1 FROM summer_permission_user_role x
    WHERE x.domain_key IS NOT NULL AND x.username IS NOT NULL
    AND NOT EXISTS(SELECT 1 FROM summer_permission_user p WHERE p.domain_key=x.domain_key AND p.username=x.username));
INSERT INTO tenant_grant_integrity SELECT EXISTS(SELECT 1 FROM summer_permission_user_role x
    WHERE x.domain_key IS NOT NULL AND x.role_id IS NOT NULL
    AND NOT EXISTS(SELECT 1 FROM summer_permission_role p WHERE p.domain_key=x.domain_key AND p.role_id=x.role_id));
INSERT INTO tenant_grant_integrity SELECT EXISTS(SELECT 1 FROM summer_role_permission x
    WHERE x.domain_key IS NOT NULL AND x.role_id IS NOT NULL
    AND NOT EXISTS(SELECT 1 FROM summer_permission_role p WHERE p.domain_key=x.domain_key AND p.role_id=x.role_id));
INSERT INTO tenant_grant_integrity SELECT EXISTS(SELECT 1 FROM summer_role_permission x
    WHERE x.domain_key IS NOT NULL AND x.permission_id IS NOT NULL
    AND NOT EXISTS(SELECT 1 FROM summer_permission p WHERE p.domain_key=x.domain_key AND p.permission_id=x.permission_id));
INSERT INTO tenant_grant_integrity SELECT EXISTS(SELECT 1 FROM summer_role_platform_permission x
    WHERE x.catalog_domain_key IS NOT NULL AND x.permission_id IS NOT NULL
    AND NOT EXISTS(SELECT 1 FROM summer_permission p WHERE p.domain_key=x.catalog_domain_key AND p.permission_id=x.permission_id));
INSERT INTO tenant_grant_integrity SELECT EXISTS(SELECT 1 FROM summer_role_platform_permission x
    WHERE x.domain_key IS NOT NULL AND x.role_id IS NOT NULL
    AND NOT EXISTS(SELECT 1 FROM summer_permission_role p WHERE p.domain_key=x.domain_key AND p.role_id=x.role_id));

DROP TEMPORARY TABLE tenant_grant_integrity;
COMMIT;
SET SESSION foreign_key_checks = @saved_fk_checks;
ALTER TABLE summer_role_platform_permission ADD CONSTRAINT ck_catalog_grant_tenant
    CHECK(domain_key LIKE 'TENANT:%');
