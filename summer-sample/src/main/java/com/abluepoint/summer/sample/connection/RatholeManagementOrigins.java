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

    private static String normalize(String value) {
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
            boolean tls = scheme.equals("https");
            boolean loopback = host.equals("127.0.0.1") || host.equals("[::1]");
            if (!tls && !(scheme.equals("http") && loopback)) throw new IllegalArgumentException();
            int port = uri.getPort();
            return scheme + "://" + host + (port == -1 || port == (tls ? 443 : 80) ? "" : ":" + port);
        } catch (IllegalArgumentException invalid) {
            throw ConnectionError.INVALID.message("管理接口需填写 HTTPS 源地址，本机环回可使用 HTTP");
        }
    }
}
