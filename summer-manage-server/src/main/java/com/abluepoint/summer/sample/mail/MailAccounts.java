package com.abluepoint.summer.sample.mail;

import com.abluepoint.summer.common.error.RecoveryAction;
import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Transactional;

@Service
class MailAccounts {
    private static final Logger LOG = LoggerFactory.getLogger(MailAccounts.class);
    record Settings(String email, String username, String smtpHost, int smtpPort,
                    boolean sslEnabled, boolean starttlsEnabled, String remark) {}
    record Account(int id, String email, String username, String smtpHost, int smtpPort,
                   boolean sslEnabled, boolean starttlsEnabled, String remark, long version, Instant createdAt,
                   boolean passwordConfigured) {}
    record SenderSettings(String displayName, long version) {}
    record Page(List<Account> items, long total, int page, int size, SenderSettings senderSettings) {}
    private record SmtpAccount(Settings settings, String passwordCipher) {}
    private static final String SMTP_ACCOUNT = """
            select email,username,smtp_host,smtp_port,ssl_enabled,starttls_enabled,password_cipher
            from summer_mail_account where id=?
            """;

    private final JpaQueries db;
    private final MailSendRecords sendRecords;
    private final TextEncryptor encryption;

    MailAccounts(JpaQueries db, MailSendRecords sendRecords,
            @Value("${SUMMER_SECURITY_MASTER_KEY:${summer.sample.security.master-key:}}") String masterKey) {
        this.db = db;
        this.sendRecords = sendRecords;
        encryption = masterKey.isBlank() ? null : Encryptors.delux(masterKey, "6d61696c2d6163636f756e74732d7631");
    }

    @Transactional(readOnly = true)
    public Page search(String email, int page, int size) {
        String pattern = JpaQueries.contains(email.strip());
        String filter = " from summer_mail_account where lower(email) like lower(?) escape '!'";
        long total = db.queryForObject("select count(*)" + filter, Long.class, pattern);
        var items = db.query("""
                select id,email,username,smtp_host,smtp_port,ssl_enabled,starttls_enabled,remark,version,created_at,
                    password_cipher is not null as password_configured
                """ + filter + " order by id desc limit ? offset ?", (row, index) -> new Account(
                row.getInt("id"), row.getString("email"), row.getString("username"), row.getString("smtp_host"),
                row.getInt("smtp_port"), row.getBoolean("ssl_enabled"), row.getBoolean("starttls_enabled"),
                row.getString("remark"), row.getLong("version"), row.getInstant("created_at"),
                row.getBoolean("password_configured")),
                pattern, size, (long) page * size);
        return new Page(items, total, page, size, senderSettings());
    }

    private SenderSettings senderSettings() {
        return db.queryForObject("select display_name,version from summer_mail_sender_settings where id=1",
                (row, index) -> new SenderSettings(row.getString("display_name"), row.getLong("version")));
    }

    public SenderSettings updateSenderSettings(String displayName, long version) {
        String name = displayName.strip();
        int updated = db.update("""
                update summer_mail_sender_settings set display_name=?,version=version+1 where id=1 and version=?
                """, name, version);
        if (updated != 1) throw MailError.SENDER_SETTINGS_STALE.exception();
        return new SenderSettings(name, version + 1);
    }

    public void create(Settings settings) {
        validate(settings);
        db.update("""
                insert into summer_mail_account
                    (email,username,smtp_host,smtp_port,ssl_enabled,starttls_enabled,remark)
                values (?,?,?,?,?,?,?)
                """, settings.email(), settings.username(), settings.smtpHost(), settings.smtpPort(),
                settings.sslEnabled(), settings.starttlsEnabled(), settings.remark());
    }

    public void update(int id, long version, Settings settings) {
        validate(settings);
        checkVersion(db.update("""
                update summer_mail_account set email=?,username=?,smtp_host=?,smtp_port=?,ssl_enabled=?,
                    starttls_enabled=?,remark=?,version=version+1
                where id=? and version=?
                """, settings.email(), settings.username(), settings.smtpHost(), settings.smtpPort(), settings.sslEnabled(),
                settings.starttlsEnabled(), settings.remark(), id, version));
    }

    public void updatePassword(int id, long version, String password) {
        checkVersion(db.update("""
                update summer_mail_account set password_cipher=?,version=version+1 where id=? and version=?
                """, encrypt(password), id, version));
    }

    public SmtpTestMail.Result sendTest(int id, long version, String recipient) {
        var accounts = smtpAccounts(" and version=?", id, version);
        checkVersion(accounts.size());
        return send(id, accounts.getFirst(), recipient, "", SmtpTestMail.SUBJECT, SmtpTestMail.BODY, false);
    }

    SmtpTestMail.Result sendTemplate(int id, String recipient, String senderName, String subject, String body) {
        var accounts = smtpAccounts("", id);
        if (accounts.isEmpty()) throw MailError.STALE.exception();
        return send(id, accounts.getFirst(), recipient, senderName, subject, body, true);
    }

    private List<SmtpAccount> smtpAccounts(String filter, Object... parameters) {
        return db.query(SMTP_ACCOUNT + filter, (row, index) -> new SmtpAccount(new Settings(
                row.getString("email"), row.getString("username"), row.getString("smtp_host"),
                row.getInt("smtp_port"), row.getBoolean("ssl_enabled"), row.getBoolean("starttls_enabled"), null),
                row.getString("password_cipher")), parameters);
    }

    private SmtpTestMail.Result send(int id, SmtpAccount account, String recipient, String senderName,
                                     String subject, String body, boolean html) {
        String displayName = senderName.isBlank() ? senderSettings().displayName() : senderName;
        String record = sendRecords.start(id, account.settings().email(), displayName, recipient, subject);
        var result = sendWithCredentials(account, recipient, displayName, subject, body, html);
        try {
            sendRecords.finish(record, result);
        } catch (DataAccessException | TransactionException failure) {
            // SMTP has already responded. Preserve that response and leave the record unconfirmed.
            LOG.warn("Unable to finalize mail send record {} ({})", record, failure.getClass().getSimpleName());
        }
        return result;
    }

    private SmtpTestMail.Result sendWithCredentials(SmtpAccount saved, String recipient, String senderName,
                                                    String subject, String body, boolean html) {
        if (saved.passwordCipher() == null) return SmtpTestMail.Result.failed(SmtpTestMail.Reason.PASSWORD_REQUIRED, null);
        if (encryption == null) return SmtpTestMail.Result.failed(SmtpTestMail.Reason.CREDENTIAL_UNAVAILABLE, null);
        String password;
        try {
            password = encryption.decrypt(saved.passwordCipher());
        } catch (IllegalStateException | IllegalArgumentException failure) {
            return SmtpTestMail.Result.failed(SmtpTestMail.Reason.CREDENTIAL_UNAVAILABLE, null);
        }
        return SmtpTestMail.send(saved.settings(), password, recipient, senderName, subject, body, html);
    }

    public void delete(int id, long version) {
        try {
            checkVersion(db.update("delete from summer_mail_account where id=? and version=?", id, version));
        } catch (DataIntegrityViolationException referenced) {
            throw MailError.IN_USE.exception();
        }
    }

    private static void validate(Settings settings) {
        if (settings.sslEnabled() && settings.starttlsEnabled()) throw MailError.TLS_CONFLICT.exception();
    }

    private static void checkVersion(int updated) {
        if (updated != 1) throw MailError.STALE.exception();
    }

    private String encrypt(String password) {
        if (encryption == null) throw SummerException.withMessage(SampleTransportReturnCode.DEPENDENCY_UNAVAILABLE,
                "Configure the Summer security master key before saving a mail account password");
        return encryption.encrypt(password);
    }

    private enum MailError implements ReturnCode {
        TLS_CONFLICT(12801, ErrorCategory.INVALID_ARGUMENT, "Choose either SSL or STARTTLS"),
        IN_USE(32802, ErrorCategory.CONFLICT, "This mail account is used by a mail template."),
        STALE(32803, ErrorCategory.CONFLICT, "The mail account has changed or been deleted. Refresh the list and try again."),
        SENDER_SETTINGS_STALE(32804, ErrorCategory.CONFLICT, "The sender settings have changed. Refresh the list and try again.");

        private final int code;
        private final ErrorCategory category;
        private final String message;

        MailError(int code, ErrorCategory category, String message) {
            this.code = code;
            this.category = category;
            this.message = message;
        }

        public int code() { return code; }
        @Override public RecoveryAction recoveryAction() {
            return this == STALE || this == SENDER_SETTINGS_STALE ? RecoveryAction.REFRESH : ReturnCode.super.recoveryAction();
        }
        public String messageKey() { return "MAIL_ACCOUNT_" + name(); }
        public String defaultMessage() { return message; }
        public ErrorCategory category() { return category; }
        SummerException exception() { return new SummerException(this); }
    }
}
