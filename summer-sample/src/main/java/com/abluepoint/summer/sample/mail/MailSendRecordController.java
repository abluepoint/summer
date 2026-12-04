package com.abluepoint.summer.sample.mail;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.validate.FieldValues;
import java.util.Objects;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/platform/mail-send-records")
class MailSendRecordController {
    private final MailSendRecords records;

    MailSendRecordController(MailSendRecords records) {
        this.records = records;
    }

    @GetMapping
    @Field(param = "keyword", style = "mailAccountSearch", required = false)
    @Field(param = "status", style = "mailSendRecordStatus", required = false)
    @Field(param = "page", style = "mailAccountPage", required = false)
    @Field(param = "size", style = "mailAccountPageSize", required = false)
    MailSendRecords.Page search(FieldValues fields) {
        String status = fields.get("status", String.class);
        return records.search(Objects.requireNonNullElse(fields.get("keyword", String.class), ""),
                status == null ? null : MailSendRecords.Status.valueOf(status),
                Objects.requireNonNullElse(fields.get("page", Integer.class), 0),
                Objects.requireNonNullElse(fields.get("size", Integer.class), 20));
    }
}
