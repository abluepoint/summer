package com.abluepoint.summer.sample.identity;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import com.abluepoint.summer.common.error.CommonErrorCode;
import com.abluepoint.summer.common.error.SummerException;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class SystemMessages {
    record Entry(String id, String title, String content, Instant createdAt, boolean unread) {}
    record Page(List<Entry> items, long total, long unread, String newest) {}

    private final JdbcTemplate db;
    private static final String ACCOUNT = "cleared_at is null and account_id=(select id from summer_auth_user where username=? and active=true)";

    private final ApplicationEventPublisher events;

    SystemMessages(JdbcTemplate db, ApplicationEventPublisher events) {
        this.events = events;
        this.db = db;
    }

    long accountId(String username) {
        return db.query("select id from summer_auth_user where username=? and active=true",
                (rs, row) -> rs.getLong(1), username).stream().findFirst()
                .orElseThrow(() -> new AccessDeniedException("Inactive account"));
    }

    private void changed(int rows, String username) {
        if (rows > 0) events.publishEvent(new SystemMessageStream.Changed(accountId(username)));
    }

    void deliver(String username, String title, String content) {
        changed(db.update("""
                insert into summer_system_message(account_id,title,content)
                select id,?,? from summer_auth_user where username=? and active=true
                """, title, content, username), username);
    }

    @Transactional(readOnly = true)
    Page list(String username, int page) {
        var items = db.query("select id,title,content,created_at,read_at from summer_system_message where "
                        + ACCOUNT + " order by id desc limit 10 offset ?",
                (rs, row) -> new Entry(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getTimestamp(4).toInstant(), rs.getTimestamp(5) == null), username, 10L * page);
        return db.queryForObject("select count(*),count(*)-count(read_at),max(id) from summer_system_message where "
                        + ACCOUNT, (rs, row) -> new Page(items, rs.getLong(1), rs.getLong(2), rs.getString(3)), username);
    }

    void clearThrough(String username, long id) {
        changed(db.update("update summer_system_message set cleared_at=CURRENT_TIMESTAMP(6) where " + ACCOUNT
                + " and id<=?", username, id), username);
    }

    record Recipient(String id, String username) {}
    record Sent(String id, String sender, String recipient, String title, String content, Instant createdAt,
                boolean read) {}
    record SentPage(List<Sent> items, long total) {}

    List<Recipient> recipients(String keyword) {
        return db.query("""
                select id,username from summer_auth_user where active=true and locate(?,username)>0
                order by (username=?) desc,username limit 30
                """, (rs, row) -> new Recipient(rs.getString(1), rs.getString(2)), keyword, keyword);
    }

    void send(String sender, long accountId, String title, String content) {
        int count = db.update("""
                insert into summer_system_message(account_id,title,content,sent_by)
                select id,?,?,? from summer_auth_user where id=? and active=true
                """, title, content, sender, accountId);
        if (count == 0) throw SummerException.withMessage(CommonErrorCode.INVALID_ARGUMENT, "收件账号不存在或已停用");
        events.publishEvent(new SystemMessageStream.Changed(accountId));
    }

    @Transactional(readOnly = true)
    SentPage history(int page) {
        var items = db.query("""
                select m.id,m.sent_by,u.username,m.title,m.content,m.created_at,m.read_at
                from summer_system_message m join summer_auth_user u on m.account_id=u.id
                where m.sent_by is not null order by m.id desc limit 10 offset ?
                """, (rs, row) -> new Sent(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant(), rs.getTimestamp(7) != null),
                10L * page);
        return new SentPage(items, db.queryForObject(
                "select count(*) from summer_system_message where sent_by is not null", Long.class));
    }

    void markRead(String username, long id, boolean through) {
        changed(db.update("update summer_system_message set read_at=CURRENT_TIMESTAMP(6) where " + ACCOUNT
                + " and read_at is null and id " + (through ? "<=" : "=") + " ?", username, id), username);
    }
}
