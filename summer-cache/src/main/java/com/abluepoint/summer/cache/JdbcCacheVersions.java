package com.abluepoint.summer.cache;

import java.util.*;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Coalescing transactional outbox: a row remains pending while delivered_revision is behind.
 * Only the greatest committed invalidation matters. Deleting a value never deletes its version.
 */
public final class JdbcCacheVersions implements CacheVersions {
    private final JdbcTemplate jdbc;
    private final String namespace;

    public JdbcCacheVersions(DataSource database, String namespace) {
        CacheScope.required(namespace);
        this.namespace = CacheScope.digest(namespace);
        jdbc = new JdbcTemplate(database);
    }

    @Override public Map<String, Long> current(Collection<String> tags) {
        var values = new HashMap<String, Long>();
        if (tags.isEmpty()) return values;
        String slots = String.join(",", Collections.nCopies(tags.size(), "?"));
        jdbc.query("select tag_id,revision from summer_cache_version where tag_id in (" + slots + ")",
                rs -> { values.put(rs.getString(1), rs.getLong(2)); }, tags.toArray());
        return values;
    }

    @Override public Change advance(String tag) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly())
            throw new IllegalStateException("Cache invalidation requires a writable transaction");
        long now = System.currentTimeMillis();
        jdbc.update("""
                insert into summer_cache_version(tag_id,cache_namespace,revision,delivered_revision,changed_at_ms,pending)
                values(?,?,1,0,?,true) on duplicate key update revision=revision+1, changed_at_ms=?,pending=true
                """, tag, namespace, now, now);
        return new Change(tag, jdbc.queryForObject(
                "select revision from summer_cache_version where tag_id=? for update", Long.class, tag), now);
    }

    @Override public List<Change> pending(int limit) {
        return jdbc.query("""
                select tag_id,revision,changed_at_ms from summer_cache_version
                where cache_namespace=? and pending=true order by changed_at_ms,tag_id limit ?
                """, (rs, i) -> new Change(rs.getString(1), rs.getLong(2), rs.getLong(3)), namespace, limit);
    }

    @Override public void published(Change c) {
        jdbc.update("""
                update summer_cache_version set delivered_revision=?,pending=false
                where cache_namespace=? and tag_id=? and revision=? and pending=true
                """, c.version(), namespace, c.tag(), c.version());
    }

    @Override public long backlog() {
        return jdbc.queryForObject("select count(*) from summer_cache_version where cache_namespace=? and pending=true", Long.class, namespace);
    }
}
