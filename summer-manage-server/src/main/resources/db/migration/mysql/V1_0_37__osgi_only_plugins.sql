-- Keep retired registrations for audit. Never infer an approved release from an old digest.
create table summer_plugin_archive as
    select * from summer_plugin where plugin_source <> 'OSGI';

delete from summer_plugin
where plugin_source <> 'OSGI' and exists (
    select 1 from summer_plugin_archive a
    where a.plugin_id = summer_plugin.plugin_id
      and a.plugin_source = summer_plugin.plugin_source
      and a.artifact_digest = summer_plugin.artifact_digest
      and a.revision = summer_plugin.revision
);

alter table summer_plugin alter column plugin_source set default 'OSGI';
alter table summer_plugin add constraint ck_summer_plugin_osgi
    check (plugin_source = 'OSGI' and install_id is not null);

-- Retire only the two historical menu identities. Preserve old rows and grant history.
-- A node with existing children can still serve as their directory.
set @retiring_menu_version = (
    select manifest_version from summer_menu_publication
    where publication_id='global' and published=true and exists (
        select 1 from summer_menu_manifest_item m
        where m.manifest_version = summer_menu_publication.manifest_version
          and m.menu_id in ('customer-insights','plugins/customer-insights')
    )
);

create temporary table retiring_plugin_pages as
    select m.menu_id from summer_menu_manifest_item m
    where m.manifest_version = @retiring_menu_version
      and m.menu_id in ('customer-insights','plugins/customer-insights')
      and not exists (select 1 from summer_menu_manifest_item child
                      where child.manifest_version=m.manifest_version and child.parent_menu_id=m.menu_id)
      and not exists (select 1 from summer_menu_domain_layout l where l.parent_menu_id=m.menu_id);

update summer_menu_manifest_item
set manifest_version = manifest_version + 1
where manifest_version = @retiring_menu_version
  and menu_id not in (select menu_id from retiring_plugin_pages);

update summer_menu_publication
set manifest_version = manifest_version + 1
where publication_id = 'global' and manifest_version = @retiring_menu_version;

drop table retiring_plugin_pages;
