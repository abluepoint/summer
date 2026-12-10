package com.abluepoint.summer.sample.identity;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class PersonalDevices {
    private static final String COOKIE = "summer_device";
    private static final Pattern DEVICE_ID = Pattern.compile("[a-f0-9-]{36}");
    private final JdbcTemplate db;

    PersonalDevices(JdbcTemplate db) {
        this.db = db;
    }

    void register(String username, HttpServletRequest request, HttpServletResponse response) {
        String existing = browserId(request);
        String identifier = existing.isEmpty() ? UUID.randomUUID().toString() : existing;
        SessionDevice device = SessionDevice.describe(request.getHeader("User-Agent"));
        String browser = device == null ? null : device.browser();
        String os = device == null ? null : device.operatingSystem();
        db.update("""
                insert into summer_personal_device
                    (account_id, fingerprint, browser, operating_system, first_seen_at, last_seen_at)
                select id, sha2(concat(id, ':', ?), 256), ?, ?, current_timestamp(6), current_timestamp(6)
                from summer_auth_user where username=? and active=true
                on duplicate key update browser=?, operating_system=?, last_seen_at=current_timestamp(6)
                """, identifier, browser, os, username, browser, os);
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(COOKIE, identifier)
                .httpOnly(true).secure(request.isSecure()).sameSite("Lax")
                .path("/").maxAge(Duration.ofDays(365)).build().toString());
    }

    List<Device> list(String username, HttpServletRequest request) {
        return db.query("""
                select d.fingerprint, d.browser, d.operating_system, d.first_seen_at, d.last_seen_at,
                       d.fingerprint=sha2(concat(u.id, ':', ?), 256) as current_device
                from summer_personal_device d join summer_auth_user u on u.id=d.account_id
                where u.username=? and u.active=true
                order by current_device desc, d.last_seen_at desc, d.fingerprint
                """, (row, index) -> new Device(row.getString("fingerprint"), row.getString("browser"),
                row.getString("operating_system"), row.getTimestamp("first_seen_at").toInstant(),
                row.getTimestamp("last_seen_at").toInstant(), row.getBoolean("current_device")),
                browserId(request), username);
    }

    void remove(String username, String fingerprint) {
        db.update("""
                delete from summer_personal_device where fingerprint=? and account_id =
                    (select id from summer_auth_user where username=? and active=true)
                """, fingerprint, username);
    }

    private static String browserId(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return "";
        return Arrays.stream(cookies).filter(cookie -> COOKIE.equals(cookie.getName()))
                .map(Cookie::getValue).filter(value -> value != null && DEVICE_ID.matcher(value).matches())
                .findFirst().orElse("");
    }

    record Device(String fingerprint, String browser, String operatingSystem,
                  Instant firstSeenAt, Instant lastSeenAt, boolean current) {}
}
