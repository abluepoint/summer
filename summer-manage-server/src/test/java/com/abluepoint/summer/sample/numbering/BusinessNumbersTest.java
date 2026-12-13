package com.abluepoint.summer.sample.numbering;

import static com.abluepoint.summer.sample.numbering.BusinessNumbers.Series.*;
import static com.abluepoint.summer.sample.numbering.BusinessNumbers.Cycle.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.abluepoint.summer.sample.numbering.NumberStore.Key;
import com.abluepoint.summer.sample.numbering.NumberStore.Ticket;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.HashSet;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@SpringBootTest
class BusinessNumbersTest {
    @Autowired private BusinessNumbers numbers;
    @Autowired private NumberStore store;
    @Autowired private JdbcTemplate db;
    @Autowired private PlatformTransactionManager tx;

    @Test
    void concurrentNumericAssignmentsCommitOnceAndRollbackLeavesAGap() {
        try (var executor = Executors.newFixedThreadPool(4)) {
            var jobs = IntStream.range(0, 32).mapToObj(i ->
                    CompletableFuture.supplyAsync(() -> numbers.numeric(id -> id), executor)).toList();
            var result = new HashSet<>(jobs.stream().map(CompletableFuture::join).toList());
            assertThat(result).hasSize(32);
            assertThat(db.queryForList("select serial_no from summer_number_issue where kind='ID'", Long.class))
                    .containsAll(result);
        }
        long[] rolledBack = new long[1];
        assertThatThrownBy(() -> numbers.numeric(id -> {
            rolledBack[0] = id;
            throw new IllegalStateException("business rollback");
        })).hasMessage("business rollback");
        long next = numbers.numeric(id -> id);
        assertThat(next).isGreaterThan(rolledBack[0]);
        assertThat(db.queryForObject("select count(*) from summer_number_issue where kind='ID' and serial_no=?",
                Integer.class, rolledBack[0])).isZero();
    }

    @Test
    void sameCodeInDifferentEnterprisesAndReadOnlyReplay() {
        var first = numbers.create(TASK, Domain.enterprise("alpha"), claim -> claim.get());
        var second = numbers.create(TASK, Domain.enterprise("beta"), claim -> claim.get());
        assertThat(first.businessCode()).isEqualTo("RW-000001").isEqualTo(second.businessCode());
        assertThat(first.id()).isNotEqualTo(second.id());
        assertThat(UUID.fromString(first.id()).version()).isEqualTo(7);
        var replay = numbers.create(TASK, Domain.enterprise("alpha"), ignored -> first);
        assertThat(replay).isEqualTo(first);
        assertThat(db.queryForObject("select count(*) from summer_number_issue where resource_id=?",
                Integer.class, first.id())).isEqualTo(2);
        assertThatThrownBy(() -> numbers.create(MAIL, Domain.enterprise("alpha"), claim -> claim.get()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void oldSnapshotIsRejectedEvenAfterBusinessRowDeletion() {
        long committed = numbers.numeric(id -> id);
        var cache = mock(RedisNumberRanges.class);
        var stale = new Ticket(Key.IDS, committed, 1, "old");
        when(cache.take(Key.IDS)).thenReturn(new RedisNumberRanges.Take("ok", null, stale),
                new RedisNumberRanges.Take("invalid", null, null));
        var service = new BusinessNumbers(new NumberAllocator(store, Optional.of(cache),
                new SimpleMeterRegistry(), 100), store, tx, "Asia/Shanghai", 100, DAY, DAY);
        long next = service.numeric(id -> id);
        assertThat(next).isGreaterThan(committed);
        verify(cache).discard(stale);
        assertThat(db.queryForObject("select count(*) from summer_number_issue where kind='ID' and serial_no=?",
                Integer.class, committed)).isOne();
    }

    @Test
    void numericAndDisplayedNumbersShareTheCommitAcrossCycles() {
        var allocator = new NumberAllocator(store, Optional.empty(), new SimpleMeterRegistry(), 100);
        var configured = new BusinessNumbers(allocator, store, tx, "Asia/Shanghai", 100, MONTH, YEAR);
        var monthly = configured.numeric(EXECUTION, Domain.enterprise("monthly"), claim -> claim.get());
        var yearly = configured.create(MAIL, Domain.platform(), claim -> claim.get());
        assertThat(monthly.id()).matches("[0-9]+");
        assertThat(monthly.businessCode()).matches("ZX-[0-9]{6}-000001");
        assertThat(yearly.businessCode()).matches("YJ-[0-9]{4}-000001");
        assertThat(configured.normalize(MAIL, yearly.businessCode().replace("-", ""))).isEqualTo(yearly.businessCode());
        assertThat(configured.normalize(MAIL, "YJ-20261213-000042")).isEqualTo("YJ-20261213-000042");
        assertThat(db.queryForObject("select count(*) from summer_number_issue where resource_id=?",
                Integer.class, monthly.id())).isEqualTo(2);
    }

    @Test
    void unavailableRedisFallsBackBeyondTheEntireReservedRange() {
        var cache = mock(RedisNumberRanges.class);
        when(cache.take(Key.IDS)).thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("test"));
        var allocator = new NumberAllocator(store, Optional.of(cache), new SimpleMeterRegistry(), 100);
        var range = store.reserve(Key.IDS, 1000);
        assertThat(allocator.next(Key.IDS, 1000).serial()).isEqualTo(range.base() + 1001);
        assertThat(allocator.next(Key.IDS, 1000).serial()).isEqualTo(range.base() + 1002);
        verify(cache, times(1)).take(Key.IDS);
    }

    @Test
    void exactCodeParsingPreservesZerosAndRejectsInvalidDates() {
        assertThat(numbers.normalize(EXECUTION, " zx 20261213 000042 ")).isEqualTo("ZX-20261213-000042");
        assertThat(numbers.normalize(EXECUTION, "ZX-20260229-000001")).isNull();
        assertThat(numbers.normalize(EXECUTION, "ZX-20261213-000000")).isNull();
        assertThat(numbers.normalize(TASK, "rw-000123")).isEqualTo("RW-000123");
        assertThat(numbers.normalize(TASK, "rw-0000123")).isNull();
        assertThat(numbers.normalize(TASK, "rw-1000000")).isEqualTo("RW-1000000");
        assertThat(numbers.normalize(TASK, "rw-9223372036854775808")).isNull();
        assertThat(numbers.normalize(PROJECT, "123")).isNull();
    }
}
