package com.abluepoint.summer.sample.numbering;

import com.abluepoint.summer.sample.persistence.JpaQueries;
import java.time.Instant;
import java.time.OffsetDateTime;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
class NumberStore {
    record Key(String kind, String domain, String type, String period) {
        static final Key IDS = new Key("ID", "GLOBAL", "ENTITY", "ALL");

        String cacheKey(String namespace) {
            return namespace + ":number:v1:" + kind + ":" + domain + ":" + type + ":" + period;
        }
    }

    record Range(long base, long version) {}
    record Ticket(Key key, long serial, long version, String token) {}

    private final JpaQueries db;

    NumberStore(JpaQueries db) {
        this.db = db;
    }

    // Called only outside a business transaction. Returning from the proxy commits the range.
    @Transactional
    public Range reserve(Key key, int size) {
        if (size < 1) throw new IllegalArgumentException("Invalid number range size");
        db.update("""
                insert into summer_number_sequence(kind,domain_key,resource_type,period_key,reserved_to,version)
                values (?,?,?,?,0,0) on duplicate key update reserved_to=reserved_to
                """, key.kind(), key.domain(), key.type(), key.period());
        Range current = db.queryForObject("""
                select reserved_to,version from summer_number_sequence
                where kind=? and domain_key=? and resource_type=? and period_key=? for update
                """, (row, i) -> new Range(row.getLong(1), row.getLong(2)),
                key.kind(), key.domain(), key.type(), key.period());
        long high = Math.addExact(current.base(), size);
        long version = Math.incrementExact(current.version());
        int changed = db.update("""
                update summer_number_sequence set reserved_to=?,version=?
                where kind=? and domain_key=? and resource_type=? and period_key=? and version=?
                """, high, version, key.kind(), key.domain(), key.type(), key.period(), current.version());
        if (changed != 1) throw new IllegalStateException("Number range was not reserved");
        return new Range(current.base(), version);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void issue(Ticket ticket, String value, String resourceId) {
        Key key = ticket.key();
        db.update("""
                insert into summer_number_issue
                (kind,domain_key,resource_type,period_key,serial_no,version,issued_value,resource_id)
                values (?,?,?,?,?,?,?,?)
                """, key.kind(), key.domain(), key.type(), key.period(), ticket.serial(), ticket.version(),
                value, resourceId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Instant now() {
        return db.queryForObject("select current_timestamp(6) as db_time", (row, i) -> {
            Object value = row.getObject(1, Object.class);
            return value instanceof OffsetDateTime time ? time.toInstant() : row.getInstant(1);
        });
    }
}
