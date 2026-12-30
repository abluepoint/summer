package com.abluepoint.summer.sample.storage;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.storage.PluginFileStore.Binding;
import com.abluepoint.summer.sample.storage.PluginFileStore.Policy;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:controlledPluginFiles;MODE=MySQL;DB_CLOSE_DELAY=0")
@DirtiesContext
class PluginFileStoreTest {
    @TempDir static Path root;
    @DynamicPropertySource static void settings(DynamicPropertyRegistry properties) {
        properties.add("summer.storage.root",root::toString);
    }
    @Autowired FileStoreManager files;
    @Autowired PluginFileStore store;
    @Autowired FileStoragePolicies policies;
    @Autowired PlatformTransactionManager transactions;
    @Autowired EntityManager em;
    @Autowired JdbcTemplate db;
    private final byte[] bytes = "synthetic-test-content".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    private final Binding owner = new Binding("ledger","install","tenant","alice","asset","one","generation","asset-doc");

    @Test void privateReferencesAreBoundToOwnerInstallationRecordAndExplicitPolicy() throws Exception {
        String repo = files.register("temporary", FileStoreManager.Type.LOCAL,"isolated").id();
        assertThatThrownBy(()->store.upload(owner,"sample.txt",bytes,"one")).isInstanceOf(SummerException.class);
        var policy = store.save(new Policy("ledger","asset-doc",repo,"",30,3,0));
        assertThatThrownBy(()->store.save(new Policy("ledger","asset-doc",repo,"",30,3,0))).isInstanceOf(SummerException.class);
        assertThatThrownBy(()->store.upload(owner,"../real.txt",bytes,"bad")).isInstanceOf(SummerException.class);
        var ref = store.upload(owner,"sample.txt",bytes,"one");
        assertThat(store.upload(owner,"sample.txt",bytes,"one")).isEqualTo(ref);
        assertThatThrownBy(()->store.upload(owner,"other.txt",bytes,"one")).isInstanceOf(SummerException.class);
        assertThat(store.list(owner)).isEmpty();
        assertThatThrownBy(()->store.download(owner,ref.id())).isInstanceOf(SummerException.class);
        assertThat(files.entries(repo,"")).isEmpty();
        String key;
        try(var paths=Files.list(root.resolve("isolated"))) { key=paths.findFirst().orElseThrow().getFileName().toString(); }
        assertThatThrownBy(()->files.read(repo,key)).isInstanceOf(SummerException.class);
        assertThatThrownBy(()->files.readRange(repo,key,0,2)).isInstanceOf(SummerException.class);
        assertThatThrownBy(()->files.delete(repo,key)).isInstanceOf(SummerException.class);
        var strangers = List.of(
                new Binding("other","install","tenant","alice","asset","one","generation","asset-doc"),
                new Binding("ledger","install","other","alice","asset","one","generation","asset-doc"),
                new Binding("ledger","install","tenant","bob","asset","one","generation","asset-doc"),
                new Binding("ledger","install","tenant","alice","asset","two","generation","asset-doc"),
                new Binding("ledger","install","tenant","alice","asset","one","recreated","asset-doc"),
                new Binding("ledger","next","tenant","alice","asset","one","generation","asset-doc"));
        for(var b:strangers) assertThatThrownBy(()->store.link(b,ref.id())).isInstanceOf(SummerException.class);
        assertThat(store.link(owner,ref.id())).isEqualTo(ref);
        assertThat(store.link(owner,ref.id())).isEqualTo(ref);
        assertThat(store.list(owner)).containsExactly(ref);
        assertThat(store.download(owner,ref.id()).bytes()).isEqualTo(bytes);
        for(var b:strangers) {
            assertThatThrownBy(()->store.download(b,ref.id())).isInstanceOf(SummerException.class);
            assertThatThrownBy(()->store.delete(b,ref.id())).isInstanceOf(SummerException.class);
        }
        assertThatThrownBy(()->files.unregister(repo)).isInstanceOf(SummerException.class);
        assertThatThrownBy(()->store.remove("ledger","asset-doc",policy.revision())).isInstanceOf(SummerException.class);
        store.delete(owner,ref.id());
        store.delete(owner,ref.id());
        assertThat(root.resolve("isolated")).isEmptyDirectory();
        store.remove("ledger","asset-doc",policy.revision());
        files.unregister(repo);
    }

    @Test void anUnavailableStoreAndAnUnlinkedUploadAreRecoveredByANewWorker() throws Exception {
        String repo = files.register("retry",FileStoreManager.Type.LOCAL,"recovery").id();
        store.save(new Policy("ledger","other-doc",repo,"",10,2,0));
        var key = new Binding("ledger","install","tenant","alice","asset","one","generation","other-doc");
        var linked = store.upload(key,"erase.txt",bytes,"erase");
        store.link(key,linked.id());
        var orphan = store.upload(key,"orphan.txt",bytes,"unused");
        var retained = store.upload(key,"keep.txt",bytes,"keep");
        store.link(key,retained.id());
        Path dir=root.resolve("recovery"),offline=root.resolve("disconnected");
        Files.move(dir,offline);
        try {
            store.delete(key,linked.id());
            assertThat(status(linked.id())).isEqualTo("DELETE_PENDING");
            assertThatThrownBy(()->store.download(key,linked.id())).isInstanceOf(SummerException.class);
        } finally { Files.move(offline,dir); }
        var restarted = new PluginFileStore(em,transactions,policies);
        long hour=System.currentTimeMillis()+3600000L;
        restarted.sweep(hour);
        restarted.sweep(hour);
        assertThat(status(linked.id())).isEqualTo("DELETED");
        assertThat(status(orphan.id())).isEqualTo("DELETED");
        assertThat(restarted.list(key)).containsExactly(retained);
        try(var paths=Files.list(dir)){assertThat(paths).hasSize(1);}
        restarted.sweep(hour+3*86400000L);
        assertThat(dir).isEmptyDirectory();
    }

    @Test void missingParentIsNotProofOfDeletionAndChangedContentIsNeverRemoved() throws Exception {
        String repo=files.register("nested",FileStoreManager.Type.LOCAL,"nested").id();
        Path folder=Files.createDirectory(root.resolve("nested/inside")), offline=root.resolve("away");
        store.save(new Policy("ledger","nested-doc",repo,"inside",5,1,0));
        var binding = new Binding("ledger","install","tenant","alice","asset","one","generation","nested-doc");
        var ref=store.upload(binding,"only-test.txt",bytes,"nested");
        store.link(binding,ref.id());
        Files.move(folder,offline);
        try {
            store.delete(binding,ref.id());
            assertThat(status(ref.id())).isEqualTo("DELETE_PENDING");
        } finally { Files.move(offline,folder); }
        Path object;
        try (var list=Files.list(folder)) { object=list.findFirst().orElseThrow(); }
        long now = System.currentTimeMillis();
        Files.writeString(object,"different");
        store.sweep(now+3_600_000);
        assertThat(status(ref.id())).isEqualTo("DELETE_PENDING");
        assertThat(object).hasContent("different");
        Files.write(object,bytes);
        store.sweep(now+7_200_000);
        assertThat(status(ref.id())).isEqualTo("DELETED");
        assertThat(folder).isEmptyDirectory();
    }

    private String status(String ref) {
        return db.queryForObject("select state from summer_plugin_attachment where attachment_id=?",String.class,ref);
    }
}
