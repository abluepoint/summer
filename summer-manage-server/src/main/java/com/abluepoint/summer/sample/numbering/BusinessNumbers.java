package com.abluepoint.summer.sample.numbering;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import com.abluepoint.summer.sample.persistence.UuidV7;
import com.abluepoint.summer.sample.numbering.NumberStore.Key;
import com.abluepoint.summer.sample.numbering.NumberStore.Ticket;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Allocates before the transaction. Call the supplied claim only for a genuinely new row. */
@Service
public class BusinessNumbers {
    public enum Cycle {
        ALL(0), YEAR(4), MONTH(6), DAY(8);

        private final int length;

        Cycle(int length) { this.length = length; }

        String key(LocalDate date) {
            return this == ALL ? "ALL" : date.format(DateTimeFormatter.BASIC_ISO_DATE).substring(0, length);
        }

        void validate(String period) {
            switch (this) {
                case DAY -> LocalDate.parse(period, DateTimeFormatter.BASIC_ISO_DATE);
                case MONTH -> YearMonth.parse(period, DateTimeFormatter.ofPattern("uuuuMM", Locale.ROOT));
                case YEAR -> Year.parse(period);
                case ALL -> { }
            }
        }
    }

    public enum Series {
        PROJECT("XM", 10), TASK("RW", 10), EXECUTION("ZX", 100), MAIL("YJ", 10);

        private final String prefix;
        private final int size;

        Series(String prefix, int size) {
            this.prefix = prefix;
            this.size = size;
        }

        String format(String period, long serial) {
            String date = period.equals("ALL") ? "" : period + "-";
            return prefix + "-" + date + String.format(Locale.ROOT, "%06d", serial);
        }

        String normalize(String input, Cycle cycle) {
            String compact = input.replace(" ", "").replace("-", "").toUpperCase(Locale.ROOT);
            if (!compact.startsWith(prefix)) return null;
            String digits = compact.substring(prefix.length());
            int offset = cycle.length;
            if (digits.length() < offset + 6 || digits.length() > offset + 19 || !digits.matches("[0-9]+")) return null;
            try {
                String period = digits.substring(0, offset);
                cycle.validate(period);
                long serial = Long.parseLong(digits.substring(offset));
                String result = format(offset == 0 ? "ALL" : period, serial);
                return serial > 0 && result.replace("-", "").equals(compact) ? result : null;
            } catch (NumberFormatException | DateTimeParseException invalid) {
                return null;
            }
        }
    }

    public record Assignment(String id, String businessCode, Instant createdAt) {}

    private final NumberAllocator allocator;
    private final NumberStore store;
    private final TransactionTemplate writes;
    private final ZoneId zone;
    private final int idSize;
    private final Cycle executionCycle;
    private final Cycle mailCycle;

    BusinessNumbers(NumberAllocator allocator, NumberStore store, PlatformTransactionManager manager,
                    @Value("${summer.numbering.zone:Asia/Shanghai}") String zone,
                    @Value("${summer.numbering.id-range-size:1000}") int idSize,
                    @Value("${summer.numbering.execution-cycle:DAY}") Cycle executionCycle,
                    @Value("${summer.numbering.mail-cycle:DAY}") Cycle mailCycle) {
        this.allocator = allocator;
        this.store = store;
        this.writes = new TransactionTemplate(manager);
        this.zone = ZoneId.of(zone);
        this.idSize = idSize;
        this.executionCycle = executionCycle;
        this.mailCycle = mailCycle;
    }

    /** The application assigns this ID explicitly. Never combine with IDENTITY. */
    public <T> T numeric(Function<Long, T> insert) {
        return write(null, null, null, true, claim -> insert.apply(Long.parseLong(claim.get().id())));
    }

    public <T> T numeric(Series series, Domain domain, Function<Supplier<Assignment>, T> work) {
        return write(series, domain, null, true, work);
    }

    public <T> T create(Series series, Domain domain, Function<Supplier<Assignment>, T> work) {
        return write(series, domain, null, false, work);
    }

    /** Imported projects and client-selected project IDs retain their existing identity. */
    public <T> T project(Domain domain, String projectId, Function<Supplier<Assignment>, T> work) {
        return write(Series.PROJECT, domain, projectId, false, work);
    }

    private <T> T write(Series series, Domain domain, String suppliedId, boolean numeric,
                        Function<Supplier<Assignment>, T> work) {
        if (series != null && (series == Series.MAIL) != domain.equals(Domain.platform()))
            throw new IllegalArgumentException("Invalid number domain");
        String period = period(series, Instant.now());
        for (int attempt = 0; attempt < 3; attempt++) {
            Ticket id = suppliedId == null ? allocator.next(Key.IDS, idSize) : null;
            Ticket code = series == null ? null : allocator.next(
                    new Key("CODE", domain.key(), series.name(), period), series.size);
            Claim claim = new Claim(id, code, series, suppliedId, numeric);
            try {
                T result = writes.execute(status -> {
                    claim.createdAt = cycle(series) != Cycle.ALL ? store.now() : Instant.now();
                    if (!period(series, claim.createdAt).equals(claim.period())) {
                        status.setRollbackOnly();
                        return null;
                    }
                    return work.apply(claim);
                });
                if (period.equals(period(series, claim.createdAt))) return result;
                period = period(series, claim.createdAt);
            } catch (DuplicateKeyException collision) {
                // Only a duplicate in the immutable receipt table indicates a replayed range.
                if (claim.inserting == null) throw collision;
                allocator.discard(claim.inserting);
            }
        }
        throw SummerException.withMessage(SampleTransportReturnCode.DEPENDENCY_UNAVAILABLE,
                "暂时无法分配唯一编号，请稍后重试");
    }

    private String period(Series series, Instant instant) {
        return cycle(series).key(instant.atZone(zone).toLocalDate());
    }

    private Cycle cycle(Series series) {
        if (series == Series.EXECUTION) return executionCycle;
        if (series == Series.MAIL) return mailCycle;
        return Cycle.ALL;
    }

    public String normalize(Series series, String input) {
        // A complete historical number remains searchable after a period policy change.
        String supplied = input.strip().toUpperCase(Locale.ROOT);
        for (Cycle cycle : Cycle.values()) {
            if (supplied.equals(series.normalize(supplied, cycle))) return supplied;
        }
        return series.normalize(input, cycle(series));
    }

    private final class Claim implements Supplier<Assignment> {
        private final Ticket id;
        private final Ticket code;
        private final Series series;
        private final String suppliedId;
        private final boolean numeric;
        private Instant createdAt;
        private Ticket inserting;
        private Assignment assigned;

        Claim(Ticket id, Ticket code, Series series, String suppliedId, boolean numeric) {
            this.numeric = numeric;
            this.id = id;
            this.code = code;
            this.series = series;
            this.suppliedId = suppliedId;
        }

        String period() { return code == null ? "ALL" : code.key().period(); }

        @Override
        public Assignment get() {
            if (assigned != null) return assigned;
            String resourceId = suppliedId != null ? suppliedId
                    : numeric ? Long.toString(id.serial()) : UuidV7.next();
            String value = code == null ? null : series.format(period(), code.serial());
            if (id != null) record(id, resourceId, resourceId);
            if (code != null) record(code, value, resourceId);
            assigned = new Assignment(resourceId, value, createdAt);
            return assigned;
        }

        private void record(Ticket ticket, String value, String resourceId) {
            inserting = ticket;
            store.issue(ticket, value, resourceId);
            inserting = null;
        }
    }
}
