-- Isolate historical jobs. A tenant operator must never create a platform schedule by upgrading.
-- LIKE copies indexes and checks but omits the foreign keys. Rebuild only the task relationships.
CREATE TABLE summer_new_task_definition LIKE summer_task_definition;
CREATE TABLE summer_new_task_execution LIKE summer_task_execution;
CREATE TABLE summer_new_task_execution_attempt LIKE summer_task_execution_attempt;
CREATE TABLE summer_new_task_trigger_receipt LIKE summer_task_trigger_receipt;
CREATE TABLE summer_new_task_progress_event LIKE summer_task_progress_event;

-- MySQL removes the dropped column from composite keys. Names, numbers and receipts are now global.
ALTER TABLE summer_new_task_definition
    DROP COLUMN tenant_id,
    RENAME INDEX ix_summer_task_definition_enterprise_status TO ix_summer_task_definition_status;
ALTER TABLE summer_new_task_execution
    DROP COLUMN tenant_id,
    ADD CONSTRAINT fk_platform_execution_task FOREIGN KEY (task_id) REFERENCES summer_new_task_definition(task_id);
ALTER TABLE summer_new_task_execution_attempt
    ADD CONSTRAINT fk_platform_attempt_execution FOREIGN KEY (execution_id) REFERENCES summer_new_task_execution(execution_id);
ALTER TABLE summer_new_task_trigger_receipt
    DROP COLUMN tenant_id,
    ADD CONSTRAINT fk_platform_trigger_task FOREIGN KEY (task_id) REFERENCES summer_new_task_definition(task_id);
ALTER TABLE summer_new_task_progress_event
    DROP COLUMN tenant_id,
    ADD CONSTRAINT fk_platform_progress_task FOREIGN KEY (task_id) REFERENCES summer_new_task_definition(task_id),
    ADD CONSTRAINT fk_platform_progress_execution FOREIGN KEY (execution_id) REFERENCES summer_new_task_execution(execution_id);

-- Swap both complete sets atomically, including execution attempts.
RENAME TABLE
    summer_task_definition TO summer_legacy_task_definition,
    summer_task_execution TO summer_legacy_task_execution,
    summer_task_execution_attempt TO summer_legacy_task_execution_attempt,
    summer_task_trigger_receipt TO summer_legacy_task_trigger_receipt,
    summer_task_progress_event TO summer_legacy_task_progress_event,
    summer_new_task_definition TO summer_task_definition,
    summer_new_task_execution TO summer_task_execution,
    summer_new_task_execution_attempt TO summer_task_execution_attempt,
    summer_new_task_trigger_receipt TO summer_task_trigger_receipt,
    summer_new_task_progress_event TO summer_task_progress_event;

-- All children reference a definition. Omit empty archives on clean installations.
SET @summer_empty_archive = IF(EXISTS(SELECT 1 FROM summer_legacy_task_definition),
    'DO 0', 'DROP TABLE summer_legacy_task_progress_event, summer_legacy_task_trigger_receipt, summer_legacy_task_execution_attempt, summer_legacy_task_execution, summer_legacy_task_definition');
PREPARE summer_archive_cleanup FROM @summer_empty_archive;
EXECUTE summer_archive_cleanup;
DEALLOCATE PREPARE summer_archive_cleanup;
