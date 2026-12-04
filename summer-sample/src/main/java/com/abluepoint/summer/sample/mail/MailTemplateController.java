package com.abluepoint.summer.sample.mail;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.validate.FieldValues;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/platform/mail-templates")
class MailTemplateController {
    private final MailTemplates templates;

    MailTemplateController(MailTemplates templates) {
        this.templates = templates;
    }

    @GetMapping
    @Field(param = "keyword", style = "mailAccountSearch", required = false)
    @Field(param = "page", style = "mailAccountPage", required = false)
    @Field(param = "size", style = "mailAccountPageSize", required = false)
    MailTemplates.Page search(FieldValues fields) {
        return templates.search(Objects.requireNonNullElse(fields.get("keyword", String.class), ""),
                Objects.requireNonNullElse(fields.get("page", Integer.class), 0),
                Objects.requireNonNullElse(fields.get("size", Integer.class), 20));
    }

    @GetMapping("/accounts")
    List<MailTemplates.AccountOption> accountOptions() {
        return templates.accountOptions();
    }

    @GetMapping("/{id}")
    @Field(param = "id", style = "mailAccountId")
    MailTemplates.Detail detail(FieldValues fields) {
        return templates.detail(fields.get("id", Integer.class));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Field(param = "name", style = "mailTemplateName")
    @Field(param = "code", style = "mailTemplateCode")
    @Field(param = "accountId", style = "mailAccountId")
    @Field(param = "senderName", style = "mailAccountSenderDisplayName", required = false, nullable = true)
    @Field(param = "subject", style = "mailTemplateSubject")
    @Field(param = "content", style = "mailTemplateContent")
    Map<String, Boolean> create(FieldValues fields) {
        templates.create(settings(fields));
        return Map.of("created", true);
    }

    @PutMapping("/{id}")
    @Field(param = "id", style = "mailAccountId")
    @Field(param = "version", style = "mailAccountPositiveLong")
    @Field(param = "name", style = "mailTemplateName")
    @Field(param = "code", style = "mailTemplateCode")
    @Field(param = "accountId", style = "mailAccountId")
    @Field(param = "senderName", style = "mailAccountSenderDisplayName", required = false, nullable = true)
    @Field(param = "subject", style = "mailTemplateSubject")
    @Field(param = "content", style = "mailTemplateContent")
    Map<String, Boolean> update(FieldValues fields) {
        templates.update(fields.get("id", Integer.class), fields.get("version", Long.class), settings(fields));
        return Map.of("updated", true);
    }

    @DeleteMapping("/{id}")
    @Field(param = "id", style = "mailAccountId")
    @Field(param = "version", style = "mailAccountPositiveLong")
    Map<String, Boolean> delete(FieldValues fields) {
        templates.delete(fields.get("id", Integer.class), fields.get("version", Long.class));
        return Map.of("deleted", true);
    }

    private static MailTemplates.Settings settings(FieldValues fields) {
        return new MailTemplates.Settings(fields.get("name", String.class).strip(), fields.get("code", String.class),
                fields.get("accountId", Integer.class),
                Objects.requireNonNullElse(fields.get("senderName", String.class), "").strip(),
                fields.get("subject", String.class).strip(), fields.get("content", String.class));
    }
}
