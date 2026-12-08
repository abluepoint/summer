package com.abluepoint.summer.sample.connection;

import java.net.URI;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class RatholeManagementOrigins {
    private final Set<String> allowed;

    RatholeManagementOrigins(@Value("${summer.sample.rathole.management-origins:http://127.0.0.1:8233,http://127.0.0.1:8234}") String origins) {
        allowed = Arrays.stream(origins.split(",")).map(String::trim).filter(value -> !value.isEmpty())
                .map(RatholeManagementOrigins::normalize).collect(Collectors.toUnmodifiableSet());
    }

    String requireAllowed(String value) {
        String origin = normalize(value);
        if (!allowed.contains(origin)) {
            throw ConnectionError.INVALID.message("管理接口地址未加入 Summer 的 rathole 管理地址允许列表");
        }
        return origin;
    }

    static String normalize(String value) {
        try {
            URI uri = URI.create(value);
            String host = uri.getHost();
            String scheme = uri.getScheme();
            if (host == null || scheme == null || uri.getRawUserInfo() != null ||
                    uri.getRawQuery() != null || uri.getRawFragment() != null ||
                    uri.getRawAuthority().endsWith(":") || uri.getPort() == 0 || uri.getPort() > 65535 ||
                    !(uri.getRawPath().isEmpty() || uri.getRawPath().equals("/"))) {
                throw new IllegalArgumentException();
            }
            host = host.toLowerCase(Locale.ROOT);
            scheme = scheme.toLowerCase(Locale.ROOT);
            if (!scheme.equals("http") && !scheme.equals("https")) throw new IllegalArgumentException();
            boolean tls = scheme.equals("https");
            int port = uri.getPort();
            return scheme + "://" + host + (port == -1 || port == (tls ? 443 : 80) ? "" : ":" + port);
        } catch (IllegalArgumentException invalid) {
            throw ConnectionError.INVALID.message("管理接口需填写 HTTP 或 HTTPS 源地址");
        }
    }
}
