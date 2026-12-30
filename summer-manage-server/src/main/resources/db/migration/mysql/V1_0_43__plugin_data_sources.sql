-- One immutable receipt per change. Only the highest revision per plugin can be active.
-- Pre-install bindings deliberately do not require an existing summer_plugin row.
create table summer_plugin_data_source (
    operation_id varchar(64) not null primary key,
    fingerprint varchar(64) not null,
    plugin_id varchar(120) not null,
    revision bigint not null,
    removed boolean not null,
    isolation_mode varchar(20) not null,
    table_prefix varchar(32),
    schema_name varchar(48),
    initialize_tables boolean not null,
    source_bean varchar(120) not null,
    migration_bean varchar(120),
    actor varchar(200) not null,
    request_id varchar(200) not null,
    changed_at timestamp(6) not null,
    constraint uk_plugin_data_source_revision unique (plugin_id, revision),
    constraint ck_plugin_data_source_namespace check (
        (isolation_mode = 'TABLE_PREFIX' and table_prefix is not null and schema_name is null)
        or (isolation_mode = 'SCHEMA' and schema_name is not null and table_prefix is null)
    )
);
