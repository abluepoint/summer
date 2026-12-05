package com.abluepoint.summer.sample.mail;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class MailSendRecords {
    enum Status { ACCEPTED, FAILED, UNCONFIRMED }

    record Entry(String id, String senderEmail, String senderName, String recipientEmail, String subject, Status status,
                 SmtpTestMail.Reason reason, Integer smtpCode, Instant startedAt, Instant finishedAt) {}
    record Page(List<Entry> items, long total, int page, int size) {}

    private final JdbcTemplate db;

    MailSendRecords(JdbcTemplate db) {
        this.db = db;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public String start(int accountId, String senderEmail, String senderName, String recipientEmail, String subject) {
        String id = UUID.randomUUID().toString();
        // Keep the sender snapshot even if the account is renamed or deleted later.
        db.update("""
                insert into summer_mail_send_record
                    (id,account_id,sender_email,sender_name,recipient_email,subject,status)
                values (?,?,?,?,?,?,'UNCONFIRMED')
                """, id, accountId, senderEmail, senderName, recipientEmail, subject);
        return id;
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
        if (!keyword.isBlank()) {
            String match = "%" + keyword.strip().replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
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
                select id,sender_email,sender_name,recipient_email,subject,status,reason,smtp_code,started_at,finished_at
                """ + filter + " order by started_at desc,id desc limit ? offset ?",
                (row, index) -> read(row), args.toArray());
        return new Page(items, total, page, size);
    }

    private static Entry read(ResultSet row) throws SQLException {
        String reason = row.getString("reason");
        var finishedAt = row.getTimestamp("finished_at");
        return new Entry(row.getString("id"), row.getString("sender_email"), row.getString("sender_name"),
                row.getString("recipient_email"), row.getString("subject"), Status.valueOf(row.getString("status")),
                reason == null ? null : SmtpTestMail.Reason.valueOf(reason), row.getObject("smtp_code", Integer.class),
                row.getTimestamp("started_at").toInstant(), finishedAt == null ? null : finishedAt.toInstant());
    }
}
