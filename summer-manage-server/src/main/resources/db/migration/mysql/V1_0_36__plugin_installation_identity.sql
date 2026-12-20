alter table summer_plugin add column install_id varchar(36) null;
update summer_plugin set install_id = uuid() where plugin_source = 'OSGI' and install_id is null;
create unique index uk_plugin_installation on summer_plugin (install_id);
