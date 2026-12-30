package com.abluepoint.summer.sample.plugin;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import java.sql.DriverManager;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.*;

class OsgiPluginMigrationTest {
    @Test void sourceBindingsCanPrecedeInstallationAndKeepTheirOwnRevision() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:h2:mem:plugin-database;MODE=MySQL");
             var sql = db.createStatement()) {
            ScriptUtils.executeSqlScript(db, new ClassPathResource("db/migration/mysql/V1_0_43__plugin_data_sources.sql"));
            String insert = """
                    insert into summer_plugin_data_source(operation_id,fingerprint,plugin_id,revision,removed,
                      isolation_mode,table_prefix,schema_name,initialize_tables,source_bean,actor,request_id,changed_at)
                    values('%s','digest','before-install',%d,false,'TABLE_PREFIX','acct_',%s,false,
                      'dataSource','test','request',current_timestamp)
                    """;
            assertThat(sql.executeUpdate(insert.formatted("first",1,"null"))).isOne();
            assertThatThrownBy(() -> sql.executeUpdate(insert.formatted("duplicate",1,"null"))).isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> sql.executeUpdate(insert.formatted("mixed",2,"'extra'"))).isInstanceOf(SQLException.class);
        }
    }

    @Test void archivesOldSourcesAndPreservesTheVerifiedReleaseAndMenu() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:h2:mem:plugin-upgrade;MODE=MySQL");
             var sql = db.createStatement()) {
            ScriptUtils.executeSqlScript(db, new ClassPathResource("db/fixtures/mysql/V28__trusted_plugins.sql"));
            sql.executeUpdate("""
                    insert into summer_plugin(plugin_id,version,artifact_digest,status,trusted_flag,diagnostic,
                    revision,created_at,updated_at) values ('customer-insights','1.0.0','sha256:customer-insights-v1',
                    'ENABLED',true,'existing',9,current_timestamp,current_timestamp)
                    """);
            ScriptUtils.executeSqlScript(db, new ClassPathResource("db/migration/mysql/V1_0_35__osgi_plugin_releases.sql"));
            ScriptUtils.executeSqlScript(db, new ClassPathResource("db/migration/mysql/V1_0_36__plugin_installation_identity.sql"));
            sql.executeUpdate("""
                    insert into summer_plugin(plugin_id,version,artifact_digest,status,trusted_flag,diagnostic,
                    revision,created_at,updated_at,plugin_source,install_id) values ('echo-demo','1.0.0','sha256:demo',
                    'DISABLED',true,'verified',5,current_timestamp,current_timestamp,'OSGI','installation')
                    """);
            sql.execute("create table summer_menu_publication(publication_id varchar(32), published boolean, manifest_version bigint)");
            sql.execute("create table summer_menu_manifest_item(menu_id varchar(160), parent_menu_id varchar(160), manifest_version bigint)");
            sql.execute("create table summer_menu_domain_layout(parent_menu_id varchar(160))");
            sql.execute("insert into summer_menu_publication values ('global',true,66)");
            sql.execute("""
                    insert into summer_menu_manifest_item values
                    ('plugins/customer-insights',null,66), ('plugins/echo-demo/demo',null,66), ('plugins',null,66),
                    ('historical',null,51)
                    """);
            ScriptUtils.executeSqlScript(db, new ClassPathResource("db/migration/mysql/V1_0_37__osgi_only_plugins.sql"));
            try (var rs = sql.executeQuery("select * from summer_plugin_archive")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("plugin_source")).isEqualTo("BUILTIN");
                assertThat(rs.getLong("revision")).isEqualTo(9);
                assertThat(rs.next()).isFalse();
            }
            try (var rs = sql.executeQuery("select * from summer_plugin")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("plugin_source")).isEqualTo("OSGI");
                assertThat(rs.getString("install_id")).isEqualTo("installation");
                assertThat(rs.getString("status")).isEqualTo("DISABLED");
                assertThat(rs.getLong("revision")).isEqualTo(5);
                assertThat(rs.next()).isFalse();
            }
            assertThatThrownBy(() -> sql.executeUpdate("update summer_plugin set plugin_source='OTHER'"))
                    .isInstanceOf(SQLException.class);
            try (var rs = sql.executeQuery("""
                    select menu_id from summer_menu_manifest_item where manifest_version =
                    (select manifest_version from summer_menu_publication) order by menu_id
                    """)) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1)).isEqualTo("plugins");
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1)).isEqualTo("plugins/echo-demo/demo");
                assertThat(rs.next()).isFalse();
            }
        }
    }
}
