package com.abluepoint.summer.sample.connection;

import java.net.URI;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class RatholePeerOrigins {
    private final Set<String> allowed;

    RatholePeerOrigins(@Value("${summer.sample.rathole.pairing-origins:}") String origins) {
        allowed = Arrays.stream(origins.split(",")).map(String::trim).filter(value -> !value.isEmpty())
                .map(RatholePeerOrigins::httpsOrigin).collect(Collectors.toUnmodifiableSet());
    }

    String endpoint(String websocketUrl) {
        URI url = RatholeConnections.requirePeerUrl(websocketUrl);
        String origin = httpsOrigin("https://" + url.getRawAuthority());
        if (!allowed.contains(origin)) {
            throw ConnectionError.INVALID.message("远端 Summer 地址未加入 rathole 配对地址允许列表");
        }
        return origin + RatholeAgentController.PAIRING;
    }

    private static String httpsOrigin(String value) {
        String normalized = RatholeManagementOrigins.normalize(value);
        if (!normalized.startsWith("https://")) throw new IllegalArgumentException("rathole pairing requires HTTPS");
        return normalized;
    }
}
