package com.abluepoint.summer.sample.mail;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import com.abluepoint.summer.sample.numbering.BusinessNumbers;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class MailSendRecords {
    enum Status { ACCEPTED, FAILED, UNCONFIRMED }

    record Entry(String id, String businessCode, String senderEmail, String senderName, String recipientEmail, String subject, Status status,
                 SmtpTestMail.Reason reason, Integer smtpCode, Instant startedAt, Instant finishedAt) {}
    record Page(List<Entry> items, long total, int page, int size) {}

    private final JpaQueries db;
    private final BusinessNumbers numbers;

    MailSendRecords(JpaQueries db, BusinessNumbers numbers) {
        this.db = db;
        this.numbers = numbers;
    }

    public String start(int accountId, String senderEmail, String senderName, String recipientEmail, String subject) {
        // Commit the sender snapshot and number before the external SMTP call.
        return numbers.create(BusinessNumbers.Series.MAIL, Domain.platform(), claim -> {
            var record = claim.get();
            db.update("""
                    insert into summer_mail_send_record
                        (id,business_code,account_id,sender_email,sender_name,recipient_email,subject,status,started_at)
                    values (?,?,?,?,?,?,?,'UNCONFIRMED',?)
                    """, record.id(), record.businessCode(), accountId, senderEmail, senderName, recipientEmail,
                    subject, record.createdAt());
            return record.id();
        });
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finish(String id, SmtpTestMail.Result result) {
        Status status = result.sent() ? Status.ACCEPTED
                : result.reason() == SmtpTestMail.Reason.TIMEOUT ? Status.UNCONFIRMED : Status.FAILED;
        db.update("""
                update summer_mail_send_record set status=?,reason=?,smtp_code=?,finished_at=CURRENT_TIMESTAMP(6)
                where id=? and finished_at is null
                """, status.name(), result.reason() == null ? null : result.reason().name(), result.smtpCode(), id);
    }

    @Transactional(readOnly = true)
    public Page search(String keyword, Status status, int page, int size) {
        StringBuilder filter = new StringBuilder(" from summer_mail_send_record where 1=1");
        var args = new ArrayList<Object>();
        String code = numbers.normalize(BusinessNumbers.Series.MAIL, keyword);
        if (code != null) {
            filter.append(" and business_code=?");
            args.add(code);
        } else if (!keyword.isBlank()) {
            String match = JpaQueries.contains(keyword.strip());
            filter.append(" and (lower(sender_email) like lower(?) escape '!' or lower(recipient_email) like lower(?) escape '!'"
                    + " or lower(subject) like lower(?) escape '!')");
            args.addAll(List.of(match, match, match));
        }
        if (status != null) {
            filter.append(" and status=?");
            args.add(status.name());
        }
        long total = db.queryForObject("select count(*)" + filter, Long.class, args.toArray());
        args.add(size);
        args.add((long) page * size);
        var items = db.query("""
                select id,business_code,sender_email,sender_name,recipient_email,subject,status,reason,smtp_code,started_at,finished_at
                """ + filter + " order by started_at desc,id desc limit ? offset ?",
                (row, index) -> read(row), args.toArray());
        return new Page(items, total, page, size);
    }

    private static Entry read(JpaQueries.Row row) {
        String reason = row.getString("reason");
        return new Entry(row.getString("id"), row.getString("business_code"), row.getString("sender_email"), row.getString("sender_name"),
                row.getString("recipient_email"), row.getString("subject"), Status.valueOf(row.getString("status")),
                reason == null ? null : SmtpTestMail.Reason.valueOf(reason), row.getObject("smtp_code", Integer.class),
                row.getInstant("started_at"), row.getInstant("finished_at"));
    }
}
