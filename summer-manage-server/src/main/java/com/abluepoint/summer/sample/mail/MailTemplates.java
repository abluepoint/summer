package com.abluepoint.summer.sample.mail;

import com.abluepoint.summer.common.error.RecoveryAction;
import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import java.util.List;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.TextNode;
import org.jsoup.safety.Cleaner;
import org.jsoup.safety.Safelist;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MailTemplates {
    record Settings(String name, String code, int accountId, String senderName, String subject, String content) {}
    record AccountOption(int id, String email) {}
    record Summary(int id, String name, String code, String email, String subject, long version) {}
    record Detail(Summary summary, int accountId, String senderName, String defaultSenderName, String content) {}
    record Page(List<Summary> items, long total, int page, int size) {}
    private record SendTemplate(int id, int accountId, String senderName, String subject, String content) {}

    private static final String SECURITY_EMAIL_CODE = "security_email_verification";
    private static final String TWO_STEP_CODE = "two_step_verification";
    private static final String CODE_VARIABLE = "{code}";
    private static final String EXPIRY_VARIABLE = "{expiresMinutes}";
    private static final String TABLE = " from summer_mail_template t join summer_mail_account a on a.id=t.mail_account_id";
    private static final String SUMMARY = "select t.id,t.name,t.code,a.email,t.subject,t.version";
    private static final Cleaner CLEANER = new Cleaner(new Safelist()
            .addTags("p", "br", "div", "strong", "b", "em", "i", "u", "s", "strike", "ol", "ul",
                    "li", "h1", "h2", "h3", "blockquote", "a", "img", "sub", "sup")
            .addAttributes("a", "href")
            .addProtocols("a", "href", "https", "http", "mailto")
            .addAttributes("img", "src", "alt")
            .addProtocols("img", "src", "data"));

    private final JpaQueries db;
    private final MailTemplateRepository templates;
    private final MailTemplateImages images;
    private final MailAccounts accounts;

    MailTemplates(JpaQueries db, MailTemplateImages images, MailAccounts accounts, MailTemplateRepository templates) {
        this.db = db;
        this.images = images;
        this.accounts = accounts;
        this.templates = templates;
    }

    public void sendSecurityEmailVerification(String recipient, String code, long expiresMinutes) {
        sendVerification(SECURITY_EMAIL_CODE, recipient, code, expiresMinutes);
    }

    public void sendTwoStepVerification(String recipient, String code, long expiresMinutes) {
        sendVerification(TWO_STEP_CODE, recipient, code, expiresMinutes);
    }

    private void sendVerification(String templateCode, String recipient, String code, long expiresMinutes) {
        var templates = db.query("""
                select id,mail_account_id,sender_name,subject,content from summer_mail_template
                where code in (?,?) order by case when code=? then 0 else 1 end limit 1
                """, (row, index) -> new SendTemplate(row.getInt("id"), row.getInt("mail_account_id"),
                row.getString("sender_name"), row.getString("subject"), row.getString("content")),
                templateCode, SECURITY_EMAIL_CODE, templateCode);
        if (templates.isEmpty())
            throw unavailable("请联系管理员配置验证码邮件模板");
        var template = templates.getFirst();
        String validity = Long.toString(expiresMinutes);
        String subject = template.subject().replace(EXPIRY_VARIABLE, validity);
        var content = Jsoup.parseBodyFragment(images.expand(template.id(), template.content()));
        content.outputSettings().prettyPrint(false);
        var textNodes = content.body().nodeStream(TextNode.class).toList();
        if (subject.contains(CODE_VARIABLE) || textNodes.stream().noneMatch(text -> text.getWholeText().contains(CODE_VARIABLE)))
            throw unavailable("验证码邮件模板须在正文中包含 {code}，标题中请移除该变量");
        for (var text : textNodes)
            text.text(text.getWholeText().replace(CODE_VARIABLE, code).replace(EXPIRY_VARIABLE, validity));
        if (!accounts.sendTemplate(template.accountId(), recipient, template.senderName(), subject, content.body().html()).sent())
            throw unavailable("验证码邮件发送失败，请稍后重试");
    }

    private static SummerException unavailable(String message) {
        return SummerException.withMessage(SampleTransportReturnCode.DEPENDENCY_UNAVAILABLE, message);
    }

    @Transactional(readOnly = true)
    public Page search(String keyword, int page, int size) {
        String pattern = JpaQueries.contains(keyword.strip());
        String filter = TABLE + " where lower(t.name) like lower(?) escape '!' or lower(t.code) like lower(?) escape '!'";
        long total = db.queryForObject("select count(*)" + filter, Long.class, pattern, pattern);
        var items = db.query(SUMMARY + filter + " order by t.id desc limit ? offset ?",
                (row, index) -> summary(row), pattern, pattern, size, (long) page * size);
        return new Page(items, total, page, size);
    }

    public List<AccountOption> accountOptions() {
        return db.query("select id,email from summer_mail_account order by email,id",
                (row, index) -> new AccountOption(row.getInt("id"), row.getString("email")));
    }

    @Transactional
    public Detail detail(int id) {
        if (templates.findSharedById(id).isEmpty())
            throw TemplateError.NOT_FOUND.exception();
        var results = db.query(SUMMARY + ",t.mail_account_id,t.sender_name,t.content,"
                + "(select display_name from summer_mail_sender_settings where id=1) as default_sender" + TABLE
                + " where t.id=?", (row, index) -> new Detail(summary(row), row.getInt("mail_account_id"),
                row.getString("sender_name"), row.getString("default_sender"), row.getString("content")), id);
        var detail = results.getFirst();
        return new Detail(detail.summary(), detail.accountId(), detail.senderName(), detail.defaultSenderName(),
                images.expand(id, detail.content()));
    }

    @Transactional
    public void create(Settings settings) {
        save(new MailTemplateEntity(), settings, cleanContent(settings.content()));
    }

    @Transactional
    public void update(int id, long version, Settings settings) {
        var content = cleanContent(settings.content());
        save(lock(id, version), settings, content);
    }

    @Transactional
    public void delete(int id, long version) {
        var template = lock(id, version);
        var removed = images.locations(id);
        templates.delete(template);
        images.removeAfterCommit(removed);
    }

    private MailTemplateEntity lock(int id, long version) {
        return templates.findLockedById(id).filter(template -> template.version() == version)
                .orElseThrow(TemplateError.STALE::exception);
    }

    private void save(MailTemplateEntity template, Settings settings, Document content) {
        template.edit(settings);
        try {
            // Resolve the generated id and validate the account and unique code before uploading.
            templates.saveAndFlush(template);
        } catch (DuplicateKeyException duplicate) {
            throw TemplateError.DUPLICATE_CODE.exception();
        } catch (DataIntegrityViolationException missingAccount) {
            if (missingAccount.getCause() instanceof org.hibernate.exception.ConstraintViolationException constraint
                    && constraint.getKind() == org.hibernate.exception.ConstraintViolationException.ConstraintKind.UNIQUE)
                throw TemplateError.DUPLICATE_CODE.exception();
            throw TemplateError.INVALID_ACCOUNT.exception();
        }
        template.content(images.store(template.id(), content));
    }

    private static Document cleanContent(String html) {
        var clean = CLEANER.clean(Jsoup.parseBodyFragment(html));
        clean.outputSettings().prettyPrint(false);
        if (!clean.body().hasText() && clean.selectFirst("img") == null) throw TemplateError.EMPTY_CONTENT.exception();
        String content = clean.body().html();
        if (content.length() > MailTemplateStyles.MAX_CONTENT_LENGTH) throw TemplateError.CONTENT_TOO_LARGE.exception();
        return clean;
    }

    private static Summary summary(JpaQueries.Row row) {
        return new Summary(row.getInt("id"), row.getString("name"), row.getString("code"),
                row.getString("email"), row.getString("subject"), row.getLong("version"));
    }

    private enum TemplateError implements ReturnCode {
        NOT_FOUND(32901, ErrorCategory.NOT_FOUND, "The mail template was not found."),
        DUPLICATE_CODE(32902, ErrorCategory.CONFLICT, "This mail template code already exists."),
        STALE(32903, ErrorCategory.CONFLICT, "The mail template has changed. Refresh the list and try again."),
        INVALID_ACCOUNT(12904, ErrorCategory.INVALID_ARGUMENT, "Select an existing mail account."),
        EMPTY_CONTENT(12905, ErrorCategory.INVALID_ARGUMENT, "Enter template content."),
        CONTENT_TOO_LARGE(12906, ErrorCategory.INVALID_ARGUMENT, "The mail template content is too large.");

        private final int code;
        private final ErrorCategory category;
        private final String message;

        TemplateError(int code, ErrorCategory category, String message) {
            this.code = code;
            this.category = category;
            this.message = message;
        }

        public int code() { return code; }
        @Override public RecoveryAction recoveryAction() {
            return this == STALE ? RecoveryAction.REFRESH : ReturnCode.super.recoveryAction();
        }
        public String messageKey() { return "MAIL_TEMPLATE_" + name(); }
        public String defaultMessage() { return message; }
        public ErrorCategory category() { return category; }
        SummerException exception() { return new SummerException(this); }
    }
}
