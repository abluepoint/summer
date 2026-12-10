package com.abluepoint.summer.sample.connection;

import java.net.URI;
import java.util.Locale;

final class RatholeManagementOrigins {
    private RatholeManagementOrigins() {}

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
