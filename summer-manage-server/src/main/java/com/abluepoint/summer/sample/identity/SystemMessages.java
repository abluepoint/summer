package com.abluepoint.summer.sample.identity;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class SystemMessages {
    record Entry(String id, String title, String content, Instant createdAt, boolean unread,
                 AgentTaskNotifications.Target agentSession) {}
    record Page(List<Entry> items, long total, long unread, String newest) {}

    private final JpaQueries db;
    private static final String ACCOUNT = "cleared_at is null and account_id=(select id from summer_auth_user where username=? and active=true)";
    private static final String HISTORY = "sent_by is not null and history_deleted_at is null";

    private static String byId(boolean through) {
        return through ? " and id<=?" : " and id=?";
    }

    private final ApplicationEventPublisher events;

    SystemMessages(JpaQueries db, ApplicationEventPublisher events) {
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
        var items = db.query("select id,title,content,created_at,read_at,agent_enterprise_id,agent_session_id,agent_thread_id "
                        + "from summer_system_message where "
                        + ACCOUNT + " order by id desc limit 10 offset ?",
                (rs, row) -> new Entry(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getInstant(4), rs.getInstant(5) == null,
                        rs.getString(7) == null ? null : new AgentTaskNotifications.Target(
                                rs.getString(6), rs.getObject(7, UUID.class), rs.getObject(8, UUID.class))),
                username, 10L * page);
        return db.queryForObject("select count(*),count(*)-count(read_at),max(id) from summer_system_message where "
                        + ACCOUNT, (rs, row) -> new Page(items, rs.getLong(1), rs.getLong(2), rs.getString(3)), username);
    }

    void clear(String username, long id, boolean through) {
        changed(db.update("update summer_system_message set cleared_at=CURRENT_TIMESTAMP(6) where " + ACCOUNT
                + byId(through), username, id), username);
    }

    void clearReadThrough(String username, long id) {
        changed(db.update("update summer_system_message set cleared_at=CURRENT_TIMESTAMP(6) where " + ACCOUNT
                + " and read_at is not null and id<=?", username, id), username);
    }

    record Recipient(String id, String username) {}
    record Sent(String id, String sender, String recipient, String title, String content, Instant createdAt,
                boolean read) {}
    record SentPage(List<Sent> items, long total, String newest) {}

    List<Recipient> recipients(String keyword) {
        return db.query("""
                select id,username from summer_auth_user where active=true and locate(?,username)>0
                order by (username=?) desc,username limit 30
                """, (rs, row) -> new Recipient(rs.getString(1), rs.getString(2)), keyword, keyword);
    }

    void send(String sender, long accountId, String title, String content, String sendLogId) {
        send(sender, accountId, title, content, sendLogId, null);
    }

    void send(String sender, long accountId, String title, String content, String sendLogId,
              AgentTaskNotifications.Target target) {
        int count = db.update("""
                insert into summer_system_message(account_id,title,content,sent_by,send_log_id,
                    agent_enterprise_id,agent_session_id,agent_thread_id)
                select id,?,?,?,?,?,?,? from summer_auth_user where id=? and active=true
                """, title, content, sender, sendLogId, target == null ? null : target.enterpriseId(),
                target == null ? null : target.sessionId().toString(),
                target == null || target.threadId() == null ? null : target.threadId().toString(), accountId);
        if (count == 0) throw SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT, "收件账号不存在或已停用");
        events.publishEvent(new SystemMessageStream.Changed(accountId));
    }

    @Transactional(readOnly = true)
    SentPage history(int page) {
        var items = db.query("""
                select m.id,m.sent_by,u.username,m.title,m.content,m.created_at,m.read_at
                from summer_system_message m join summer_auth_user u on m.account_id=u.id
                where %s order by m.id desc limit 10 offset ?
                """.formatted(HISTORY), (rs, row) -> new Sent(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getInstant(6), rs.getInstant(7) != null),
                10L * page);
        return db.queryForObject("select count(*),max(id) from summer_system_message where " + HISTORY,
                (rs, row) -> new SentPage(items, rs.getLong(1), rs.getString(2)));
    }

    void deleteHistory(long id, boolean through, String deleteLogId) {
        db.update("update summer_system_message set history_deleted_at=CURRENT_TIMESTAMP(6),history_delete_log_id=? where "
                + HISTORY + byId(through), deleteLogId, id);
    }

    void markRead(String username, long id, boolean through) {
        changed(db.update("update summer_system_message set read_at=CURRENT_TIMESTAMP(6) where " + ACCOUNT
                + " and read_at is null" + byId(through), username, id), username);
    }
}
