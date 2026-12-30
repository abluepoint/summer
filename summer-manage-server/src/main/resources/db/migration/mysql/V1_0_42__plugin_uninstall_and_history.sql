-- A retired installation reserves its publisher and last revision. Reinstalling never reuses them as a live revision.
alter table summer_plugin
    drop constraint ck_summer_plugin_status,
    add constraint ck_summer_plugin_lifecycle check
        (status in ('REGISTERED', 'ENABLED', 'DISABLED', 'INCOMPATIBLE', 'UNINSTALLED'));

create index ix_plugin_operation_history on summer_plugin_operation(created_at, operation_id);
create index ix_plugin_operation_by_plugin on summer_plugin_operation(plugin_id, created_at, operation_id);
