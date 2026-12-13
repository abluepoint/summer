package com.abluepoint.summer.sample.mail;

import com.abluepoint.summer.sample.testsupport.JpaFixture;
import com.abluepoint.summer.sample.persistence.JpaQueries;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.abluepoint.summer.common.error.SummerException;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.Base64;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class MailAccountSmtpTest {
    private org.springframework.context.annotation.AnnotationConfigApplicationContext mailContext;
    private MailSendRecords records(JpaQueries db) {
        return new MailSendRecords(db, mailContext.getBean(com.abluepoint.summer.sample.numbering.BusinessNumbers.class));
    }

    @org.junit.jupiter.api.AutoClose
    private final JpaFixture jpa = new JpaFixture();
    private static final String PASSWORD = "smtp-fixture-password";
    private static final String FROM = "sender@example.test";
    private static final String TO = "recipient@example.test";

    enum Reply { ACCEPT, ACCEPT_WITHOUT_NAME, REJECT_AUTH, REJECT_RECIPIENT, REQUIRE_STARTTLS }

    @Test
    void keepsATimedOutDeliveryUnconfirmed() throws Exception {
        var db = new EmbeddedDatabaseBuilder().setName("mail-sends-" + UUID.randomUUID() + ";MODE=MySQL")
                .setType(EmbeddedDatabaseType.H2).build();
        try (var connection = db.getConnection()) {
            var records = records(recordFixture(connection));
            String id = records.start(1, FROM, "", TO, SmtpTestMail.SUBJECT);
            var pending = records.search("", MailSendRecords.Status.UNCONFIRMED, 0, 20).items();
            assertThat(pending).singleElement().satisfies(entry -> assertThat(entry.finishedAt()).isNull());
            records.finish(id, SmtpTestMail.Result.failed(SmtpTestMail.Reason.TIMEOUT, null));
            records.finish(id, new SmtpTestMail.Result(true, null, null));
            var entry = records.search("", MailSendRecords.Status.UNCONFIRMED, 0, 20).items().getFirst();
            assertThat(entry.businessCode()).matches("YJ-[0-9]{8}-000001");
            assertThat(records.search(entry.businessCode().replace("-", "").toLowerCase(), null, 0, 20).items()).containsExactly(entry);
            assertThat(entry.reason()).isEqualTo(SmtpTestMail.Reason.TIMEOUT);
            assertThat(entry.finishedAt()).isAfterOrEqualTo(entry.startedAt());
        } finally {
            db.shutdown();
        }
    }

    @Test
    void rendersTheSecurityEmailTemplateThroughSmtpAndRecordsOnlyTheSubject() throws Exception {
        var db = new EmbeddedDatabaseBuilder().setName("mail-template-smtp-" + UUID.randomUUID() + ";MODE=MySQL")
                .setType(EmbeddedDatabaseType.H2)
                .addScripts("classpath:db/fixtures/mysql/V227__mail_accounts.sql",
                        "classpath:db/fixtures/mysql/V228__mail_sender_settings.sql",
                        "classpath:db/fixtures/mysql/V229__separate_mail_account_password.sql",
                        "classpath:db/fixtures/mysql/V231__mail_templates.sql").build();
        try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             var executor = Executors.newVirtualThreadPerTaskExecutor();
             var connection = db.getConnection()) {
            server.setSoTimeout(7000);
            var jdbc = recordFixture(connection);
            var records = records(jdbc);
            var accounts = new MailAccounts(jdbc, records, "test-master-key");
            var templates = new MailTemplates(jdbc, new MailTemplateImages(jdbc, null), accounts, null);
            accounts.create(new MailAccounts.Settings(FROM, "smtp-user", "127.0.0.1", server.getLocalPort(),
                    false, false, null));
            var account = accounts.search("", 0, 20).items().getFirst();
            accounts.updatePassword(account.id(), account.version(), PASSWORD);
            assertThatThrownBy(() -> templates.sendSecurityEmailVerification(TO, "001234", 10))
                    .isInstanceOf(SummerException.class);
            jdbc.update("""
                    insert into summer_mail_template (name,code,mail_account_id,sender_name,subject,content)
                    values (?,?,?,?,?,?)
                    """, "Security email", "security_email_verification", account.id(), "验证团队",
                    "验证码有效期 {expiresMinutes} 分钟", """
                            <p>验证码 <strong>{code}</strong>，{expiresMinutes} 分钟内有效。</p>
                            <img src="data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7">
                            """);
            var exchange = executor.submit(() -> exchange(server, Reply.ACCEPT));
            templates.sendSecurityEmailVerification(TO, "001234", 10);
            var message = new MimeMessage(Session.getInstance(new Properties()),
                    new ByteArrayInputStream(exchange.get(7, TimeUnit.SECONDS).getBytes(StandardCharsets.UTF_8)));
            assertThat(message.getSubject()).isEqualTo("验证码有效期 10 分钟");
            assertThat(((InternetAddress) message.getFrom()[0]).getPersonal()).isEqualTo("验证团队");
            var parts = (MimeMultipart) message.getContent();
            assertThat(parts.getCount()).isEqualTo(2);
            assertThat(parts.getBodyPart(0).getContent()).asString().contains("<strong>001234</strong>", "10 分钟内有效", "cid:");
            assertThat(parts.getBodyPart(1).isMimeType("image/gif")).isTrue();
            assertThat(records.search(TO, MailSendRecords.Status.ACCEPTED, 0, 20).items())
                    .singleElement().satisfies(record -> assertThat(record.subject()).isEqualTo(message.getSubject()));
        } finally {
            db.shutdown();
        }
    }

    @ParameterizedTest
    @EnumSource(Reply.class)
    void sendsUsingSavedCredentialsAndReportsTheSmtpOutcome(Reply reply) throws Exception {
        var db = new EmbeddedDatabaseBuilder().setName("mail-smtp-" + UUID.randomUUID() + ";MODE=MySQL")
                .setType(EmbeddedDatabaseType.H2)
                .addScripts("classpath:db/fixtures/mysql/V227__mail_accounts.sql",
                        "classpath:db/fixtures/mysql/V228__mail_sender_settings.sql",
                        "classpath:db/fixtures/mysql/V229__separate_mail_account_password.sql").build();
        try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             var executor = Executors.newVirtualThreadPerTaskExecutor();
             var connection = db.getConnection()) {
            server.setSoTimeout(7000);
            var jdbc = recordFixture(connection);
            var records = records(jdbc);
            var accounts = new MailAccounts(jdbc, records, "test-master-key");
            var configuration = new MailAccounts.Settings(FROM, "smtp-user", "127.0.0.1", server.getLocalPort(),
                    false, reply == Reply.REQUIRE_STARTTLS, null);
            accounts.create(configuration);
            var inventory = accounts.search("", 0, 20);
            var created = inventory.items().getFirst();
            assertThat(created.passwordConfigured()).isFalse();
            assertThat(accounts.sendTest(created.id(), created.version(), TO).reason())
                    .isEqualTo(SmtpTestMail.Reason.PASSWORD_REQUIRED);
            accounts.updatePassword(created.id(), created.version(), PASSWORD);
            var configured = accounts.search("", 0, 20).items().getFirst();
            assertThat(configured.passwordConfigured()).isTrue();
            var cipher = jdbc.queryForObject("select password_cipher from summer_mail_account", String.class);
            assertThat(cipher).isNotBlank().isNotEqualTo(PASSWORD);
            accounts.update(configured.id(), configured.version(), configuration);
            assertThat(jdbc.queryForObject("select password_cipher from summer_mail_account", String.class))
                    .isEqualTo(cipher);
            var account = accounts.search("", 0, 20).items().getFirst();
            var settings = inventory.senderSettings();
            assertThat(settings.displayName()).isEmpty();
            String senderName = reply == Reply.ACCEPT ? "Abluepoint 蓝点" : null;
            if (senderName != null) {
                accounts.updateSenderSettings(" " + senderName + " ", settings.version());
                assertThat(accounts.search("", 0, 20).senderSettings().displayName()).isEqualTo(senderName);
                assertThatThrownBy(() -> accounts.updateSenderSettings("Stale", settings.version()))
                        .isInstanceOf(SummerException.class);
            }
            assertThatThrownBy(() -> accounts.sendTest(account.id(), account.version() + 1, TO))
                    .isInstanceOf(SummerException.class);

            var serverExchange = executor.submit(() -> exchange(server, reply));
            var result = accounts.sendTest(account.id(), account.version(), TO);
            var message = serverExchange.get(7, TimeUnit.SECONDS);
            assertThat(result.toString()).doesNotContain(PASSWORD);
            switch (reply) {
                case ACCEPT, ACCEPT_WITHOUT_NAME -> {
                    assertThat(result.sent()).isTrue();
                    assertThat(message).contains("To: " + TO, "Subject: ").doesNotContain(PASSWORD);
                    var mime = new MimeMessage(Session.getInstance(new Properties()),
                            new ByteArrayInputStream(message.getBytes(StandardCharsets.UTF_8)));
                    var from = (InternetAddress) mime.getFrom()[0];
                    assertThat(from.getAddress()).isEqualTo(FROM);
                    assertThat(from.getPersonal()).isEqualTo(senderName);
                }
                case REJECT_AUTH -> assertThat(result.reason()).isEqualTo(SmtpTestMail.Reason.AUTHENTICATION);
                case REJECT_RECIPIENT -> {
                    assertThat(result.reason()).isEqualTo(SmtpTestMail.Reason.RECIPIENT_REJECTED);
                    assertThat(result.smtpCode()).isEqualTo(550);
                }
                case REQUIRE_STARTTLS -> assertThat(result.reason()).isEqualTo(SmtpTestMail.Reason.TLS);
            }
            assertThat(records.search(TO, null, 0, 20).total()).isEqualTo(2);
            var outcome = result.sent() ? MailSendRecords.Status.ACCEPTED : MailSendRecords.Status.FAILED;
            assertThat(records.search(FROM, outcome, 0, 20).items()).anySatisfy(entry -> {
                assertThat(entry.senderName()).isEqualTo(senderName == null ? "" : senderName);
                assertThat(entry.recipientEmail()).isEqualTo(TO);
                assertThat(entry.subject()).isEqualTo(SmtpTestMail.SUBJECT);
                assertThat(entry.reason()).isEqualTo(result.reason());
                assertThat(entry.smtpCode()).isEqualTo(result.smtpCode());
            });
            assertThat(records.search("%", null, 0, 20).items()).isEmpty();
            accounts.delete(account.id(), account.version());
            assertThat(records.search(TO, null, 0, 20).total()).isEqualTo(2);
        } finally {
            db.shutdown();
        }
    }

    private JpaQueries recordFixture(Connection connection) {
        // H2's string CHECK expression retains the session that compiled it.
        var dataSource = new SingleConnectionDataSource(connection, true);
        new ResourceDatabasePopulator(new ClassPathResource("db/fixtures/mysql/V233__mail_send_records.sql"))
                .execute(dataSource);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/mysql/V1_0_21__number_sequences.sql"))
                .execute(dataSource);
        new org.springframework.jdbc.core.JdbcTemplate(dataSource)
                .execute("alter table summer_mail_send_record add column business_code varchar(48) unique");
        return jpa.open(dataSource, context -> {
            mailContext = context;
            context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                    "mail-tests", java.util.Map.of("summer.numbering.redis-enabled", "false")));
            context.registerBean(io.micrometer.core.instrument.simple.SimpleMeterRegistry.class,
                    () -> new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
            context.scan("com.abluepoint.summer.sample.numbering");
        });
    }

    private static String exchange(ServerSocket server, Reply reply) throws Exception {
        try (var socket = server.accept();
             var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
             var writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {
            socket.setSoTimeout(7000);
            respond(writer, "220 mail.example.test");
            assertThat(reader.readLine()).startsWith("EHLO ");
            respond(writer, "250-mail.example.test", "250 AUTH PLAIN");
            if (reply == Reply.REQUIRE_STARTTLS) {
                assertThat(reader.readLine()).isIn(null, "QUIT");
                return "";
            }
            String auth = reader.readLine();
            assertThat(auth).startsWith("AUTH PLAIN ");
            assertThat(new String(Base64.getDecoder().decode(auth.substring("AUTH PLAIN ".length())), StandardCharsets.UTF_8))
                    .isEqualTo("smtp-user\u0000smtp-user\u0000" + PASSWORD);
            if (reply == Reply.REJECT_AUTH) {
                respond(writer, "535 credentials rejected");
                return "";
            }
            respond(writer, "235 authenticated");
            assertThat(reader.readLine()).isEqualTo("MAIL FROM:<" + FROM + ">");
            respond(writer, "250 OK");
            assertThat(reader.readLine()).isEqualTo("RCPT TO:<" + TO + ">");
            if (reply == Reply.REJECT_RECIPIENT) {
                respond(writer, "550 recipient rejected");
                assertThat(reader.readLine()).isEqualTo("RSET");
                respond(writer, "250 reset");
                return "";
            }
            respond(writer, "250 OK");
            assertThat(reader.readLine()).isEqualTo("DATA");
            respond(writer, "354 send body");
            var message = new StringBuilder();
            for (String line = reader.readLine(); line != null && !line.equals("."); line = reader.readLine())
                message.append(line).append('\n');
            respond(writer, "250 accepted");
            return message.toString();
        }
    }

    private static void respond(BufferedWriter writer, String... lines) throws Exception {
        for (String line : lines) writer.write(line + "\r\n");
        writer.flush();
    }
}
