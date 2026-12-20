alter table summer_plugin
    add column plugin_source varchar(16) not null default 'BUILTIN';
alter table summer_plugin
    add column display_name varchar(200) null;

create table summer_plugin_release (
    artifact_digest varchar(71) not null primary key,
    plugin_id varchar(120) not null,
    version varchar(40) not null,
    publisher varchar(120) not null,
    release_manifest longtext not null,
    snapshot_json longtext not null,
    created_at timestamp(6) not null,
    unique key uk_plugin_release_version (plugin_id, version)
) engine=InnoDB;

create table summer_plugin_operation (
    operation_id varchar(64) not null primary key,
    plugin_id varchar(120) not null,
    actor varchar(200) not null,
    request_id varchar(200) not null,
    action_name varchar(24) not null,
    expected_revision bigint not null,
    fingerprint varchar(64) not null,
    result_json longtext not null,
    created_at timestamp(6) not null
) engine=InnoDB;
