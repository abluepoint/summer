package com.abluepoint.summer.sample.authorization;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.security.web.util.matcher.IpAddressMatcher;

record ApplicationSecuritySettings(List<String> ipAllowlist, List<String> redirectUris, List<String> inAppLoginUrls) {
    private static final String OCTET = "(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])";
    private static final Pattern IPV4 = Pattern.compile(OCTET + "(?:\\." + OCTET + "){3}");
    private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F:.]+(?:/[0-9]{1,3})?");

    static List<String> entries(String text) {
        return text == null ? List.of() : Arrays.stream(text.split("[\\r\\n;；]+"))
                .map(String::strip).filter(value -> !value.isEmpty()).distinct().toList();
    }

    static List<String> validateIps(String text) {
        List<String> values = entries(text == null ? null : text.replace(',', ';').replace('，', ';'));
        for (String value : values) {
            if (ipv4Wildcard(value)) continue;
            if (IPV4.matcher(value).matches()) continue;
            if (!value.contains(":") || !IPV6.matcher(value).matches())
                throw new IllegalArgumentException("IP 白名单需要 IPv4、单个通配段的 IPv4、IPv6 或 IPv6 CIDR");
            try {
                new IpAddressMatcher(value);
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException("IP 白名单含无效的 IPv6 地址或 CIDR");
            }
        }
        return values;
    }

    static List<String> validateInAppUrls(String text) {
        List<String> values = entries(text);
        var hosts = new java.util.HashSet<String>();
        for (String value : values) {
            URI uri = URI.create(value);
            if (uri.getHost() == null || uri.getRawUserInfo() != null || value.contains("*")
                    || uri.getPort() > 65535 || uri.getPort() == 0
                    || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme())))
                throw new IllegalArgumentException("端内免登地址需要完整的 HTTP 或 HTTPS URL");
            hosts.add(uri.getHost().toLowerCase(Locale.ROOT));
        }
        if (hosts.size() > 5) throw new IllegalArgumentException("端内免登地址最多可配置 5 个域名");
        return values;
    }

    static boolean permits(String rules, String remote) {
        List<String> values = entries(rules);
        if (values.isEmpty()) return true;
        if (remote == null) return false;
        return values.stream().anyMatch(value -> {
            if (ipv4Wildcard(value))
                return IPV4.matcher(remote).matches()
                        && remote.matches(value.replace(".", "\\.").replace("*", OCTET));
            try {
                return new IpAddressMatcher(value).matches(remote);
            } catch (IllegalArgumentException invalidAddress) {
                return false;
            }
        });
    }

    private static boolean ipv4Wildcard(String value) {
        return value.indexOf('*') >= 0 && value.indexOf('*') == value.lastIndexOf('*')
                && Arrays.asList(value.split("\\.", -1)).contains("*") && IPV4.matcher(value.replace('*', '0')).matches();
    }
}
