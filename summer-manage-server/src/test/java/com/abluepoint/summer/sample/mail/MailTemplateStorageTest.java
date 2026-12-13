package com.abluepoint.summer.sample.mail;

import static org.assertj.core.api.Assertions.*;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.storage.FileStoragePolicies;
import com.abluepoint.summer.sample.storage.FileStoreManager;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@Sql(scripts = {"classpath:db/fixtures/mysql/V227__mail_accounts.sql",
        "classpath:db/fixtures/mysql/V228__mail_sender_settings.sql",
        "classpath:db/fixtures/mysql/V232__mail_template_image_storage.sql"},
        statements = "insert into summer_mail_account(email,username,password_cipher,smtp_host,smtp_port,ssl_enabled,starttls_enabled) "
                + "values ('a@example.test','test','unused','localhost',25,false,false)")
class MailTemplateStorageTest {
    @TempDir static Path root;
    @DynamicPropertySource static void storage(DynamicPropertyRegistry properties) {
        properties.add("summer.storage.root", root::toString);
    }

    @Autowired MailTemplates templates;
    @Autowired FileStoragePolicies policies;
    @Autowired FileStoreManager files;
    @Autowired PlatformTransactionManager transactions;

    @Test void keepsOneCopyAndOnlyDeletesItOnCommit() throws Exception {
        String id = files.register("Mail", FileStoreManager.Type.LOCAL, "mail").id();
        policies.saveMailTemplateImages(new FileStoragePolicies.MailTemplateImagePolicy(id, "", 0));
        String image = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+j2UsAAAAASUVORK5CYII=";
        var input = new MailTemplates.Settings("!_%", "mail", 1, "", "Test", ("<img src=\"" + image + "\">").repeat(2));
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> {
            templates.create(input);
            status.setRollbackOnly();
        });
        assertThat(files.entries(id, "")).isEmpty();
        templates.create(input);
        int key = templates.search("!_%", 0, 10).items().getFirst().id();
        assertThat(templates.detail(key).content()).contains(image);
        assertThat(files.entries(id, "")).hasSize(1);
        assertThatThrownBy(() -> templates.create(input)).isInstanceOfSatisfying(SummerException.class,
                failure -> assertThat(failure.errorCode().code()).isEqualTo("MAIL_TEMPLATE_DUPLICATE_CODE"));
        templates.update(key, 1, input);
        assertThatThrownBy(() -> templates.delete(key, 1)).isInstanceOf(SummerException.class);
        tx.executeWithoutResult(status -> {
            templates.delete(key, 2);
            status.setRollbackOnly();
        });
        assertThat(templates.detail(key).content()).contains(image);
        assertThat(files.entries(id, "")).hasSize(1);
        templates.delete(key, 2);
        assertThat(files.entries(id, "")).isEmpty();
    }
}
