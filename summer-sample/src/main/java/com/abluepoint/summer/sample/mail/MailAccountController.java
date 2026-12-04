package com.abluepoint.summer.sample.mail;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.validate.FieldValues;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/platform/mail-accounts")
class MailAccountController {
    private final MailAccounts accounts;

    MailAccountController(MailAccounts accounts) {
        this.accounts = accounts;
    }

    @GetMapping
    @Field(param = "email", style = "mailAccountSearch", required = false)
    @Field(param = "page", style = "mailAccountPage", required = false)
    @Field(param = "size", style = "mailAccountPageSize", required = false)
    MailAccounts.Page search(FieldValues fields) {
        return accounts.search(Objects.requireNonNullElse(fields.get("email", String.class), ""),
                Objects.requireNonNullElse(fields.get("page", Integer.class), 0),
                Objects.requireNonNullElse(fields.get("size", Integer.class), 20));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Field(param = "email", style = "mailAccountEmail")
    @Field(param = "username", style = "mailAccountUsername")
    @Field(param = "smtpHost", style = "mailAccountHost")
    @Field(param = "smtpPort", style = "mailAccountPort")
    @Field(param = "sslEnabled", style = "mailAccountBoolean")
    @Field(param = "starttlsEnabled", style = "mailAccountBoolean")
    @Field(param = "remark", style = "mailAccountRemark", required = false, nullable = true)
    Map<String, Boolean> create(FieldValues fields) {
        accounts.create(settings(fields));
        return Map.of("created", true);
    }

    @PutMapping("/{id}")
    @Field(param = "id", style = "mailAccountId")
    @Field(param = "version", style = "mailAccountPositiveLong")
    @Field(param = "email", style = "mailAccountEmail")
    @Field(param = "username", style = "mailAccountUsername")
    @Field(param = "smtpHost", style = "mailAccountHost")
    @Field(param = "smtpPort", style = "mailAccountPort")
    @Field(param = "sslEnabled", style = "mailAccountBoolean")
    @Field(param = "starttlsEnabled", style = "mailAccountBoolean")
    @Field(param = "remark", style = "mailAccountRemark", required = false, nullable = true)
    Map<String, Boolean> update(FieldValues fields) {
        accounts.update(fields.get("id", Integer.class), fields.get("version", Long.class),
                settings(fields));
        return Map.of("updated", true);
    }

    @PutMapping("/{id}/password")
    @Field(param = "id", style = "mailAccountId")
    @Field(param = "version", style = "mailAccountPositiveLong")
    @Field(param = "password", style = "mailAccountPassword")
    Map<String, Boolean> updatePassword(FieldValues fields) {
        accounts.updatePassword(fields.get("id", Integer.class), fields.get("version", Long.class),
                fields.get("password", String.class));
        return Map.of("updated", true);
    }

    @PutMapping("/sender-settings")
    @Field(param = "displayName", style = "mailAccountSenderDisplayName")
    @Field(param = "version", style = "mailAccountPositiveLong")
    MailAccounts.SenderSettings updateSenderSettings(FieldValues fields) {
        return accounts.updateSenderSettings(fields.get("displayName", String.class), fields.get("version", Long.class));
    }

    @PostMapping("/{id}/send-test")
    @Field(param = "id", style = "mailAccountId")
    @Field(param = "version", style = "mailAccountPositiveLong")
    @Field(param = "recipient", style = "mailAccountEmail")
    SmtpTestMail.Result sendTest(FieldValues fields) {
        return accounts.sendTest(fields.get("id", Integer.class), fields.get("version", Long.class),
                fields.get("recipient", String.class));
    }

    @DeleteMapping("/{id}")
    @Field(param = "id", style = "mailAccountId")
    @Field(param = "version", style = "mailAccountPositiveLong")
    Map<String, Boolean> delete(FieldValues fields) {
        accounts.delete(fields.get("id", Integer.class), fields.get("version", Long.class));
        return Map.of("deleted", true);
    }

    private static MailAccounts.Settings settings(FieldValues fields) {
        String remark = fields.get("remark", String.class);
        return new MailAccounts.Settings(fields.get("email", String.class), fields.get("username", String.class).strip(),
                fields.get("smtpHost", String.class), fields.get("smtpPort", Integer.class),
                fields.get("sslEnabled", Boolean.class), fields.get("starttlsEnabled", Boolean.class),
                remark == null || remark.isBlank() ? null : remark);
    }
}
