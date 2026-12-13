package com.abluepoint.summer.sample.identity;

import com.abluepoint.summer.sample.persistence.JpaQueries;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Transactional;

@Service
class LoginLogs {
    private static final Logger LOG = LoggerFactory.getLogger(LoginLogs.class);
    private static final Sort NEWEST = Sort.by(Sort.Direction.DESC, "loginDate", "id");

    record Entry(long id, String loginType, String username, String loginAddress, String browser,
                 LoginLog.Result result, Instant loginDate) {
        static Entry from(LoginLog log) {
            return new Entry(log.id(), log.loginType(), log.username(), log.loginAddress(), log.browser(),
                    log.result(), log.loginDate());
        }
    }

    record Page(List<Entry> items, long total, int page, int size) {}

    private final LoginLogRepository repository;

    LoginLogs(LoginLogRepository repository) {
        this.repository = repository;
    }

    void record(HttpServletRequest request, String username, LoginLog.Result result) {
        try {
            repository.save(new LoginLog(clean(username, 128), clean(request.getRemoteAddr(), 64),
                    clean(request.getHeader("User-Agent"), 512), result, Instant.now()));
        } catch (DataAccessException | TransactionException failure) {
            LOG.warn("Unable to write account login record ({})", failure.getClass().getSimpleName());
        }
    }

    @Transactional(readOnly = true)
    Page search(String keyword, LoginLog.Result result, int page, int size) {
        String term = keyword.strip().toLowerCase(Locale.ROOT);
        String pattern = term.isEmpty() ? null : JpaQueries.contains(term);
        var logs = repository.search(pattern, result, PageRequest.of(page, size, NEWEST));
        return new Page(logs.map(Entry::from).getContent(), logs.getTotalElements(), page, size);
    }

    private static String clean(String value, int maxLength) {
        if (value == null) return null;
        var cleaned = new StringBuilder();
        value.codePoints()
                .filter(ch -> !Character.isISOControl(ch) && ch != 0x2028 && ch != 0x2029)
                .limit(maxLength)
                .forEach(cleaned::appendCodePoint);
        return cleaned.isEmpty() ? null : cleaned.toString();
    }
}
