package com.abluepoint.summer.sample.authorization;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import static java.net.http.HttpClient.Version.HTTP_1_1;
import static java.net.http.HttpClient.Version.HTTP_2;

@Component
final class ApplicationProxy {
    static final String PREFIX = "/apps/";
    private static final Duration PROTOCOL_PROBE_TIMEOUT = Duration.ofSeconds(2);
    private static final Set<String> READ_METHODS = Set.of("GET", "HEAD");
    private static final Set<String> METHODS = Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");
    private static final Set<String> REQUEST_HEADERS = Set.of(
            "accept", "accept-encoding", "accept-language", "content-type", "content-encoding",
            "if-match", "if-none-match", "if-modified-since", "if-unmodified-since", "if-range", "range");
    private static final Set<String> RESPONSE_HEADERS = Set.of(
            "content-type", "content-encoding", "content-language", "content-disposition", "content-security-policy",
            "content-range", "accept-ranges", "etag", "last-modified", "allow");

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    private final Cache<Upstream, HttpClient.Version> protocols = Caffeine.newBuilder()
            .maximumSize(1024)
            .expireAfterWrite(Duration.ofMinutes(5))
            .build();

    String protocol(String applicationId, String serviceUrl) {
        var version = protocols.getIfPresent(new Upstream(applicationId, serviceUrl));
        return version == null ? null : version.name();
    }

    URI upstream(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("请填写转发目标地址");
        URI uri = URI.create(value);
        String origin = origin(uri);
        String path = uri.getRawPath();
        if (!safePath(path) || uri.getRawQuery() != null || uri.getRawFragment() != null)
            throw new IllegalArgumentException("转发目标须为不带查询参数和片段的 HTTP 或 HTTPS 服务地址");
        if (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        return URI.create(origin + path);
    }

    static boolean mayForward(HttpServletRequest request, HttpServletResponse response, String publicOrigin) {
        String method = request.getMethod();
        if (!METHODS.contains(method) || request.getHeader("Upgrade") != null) {
            response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return false;
        }
        if (READ_METHODS.contains(method)) return true;
        String origin = request.getHeader("Origin");
        String site = request.getHeader("Sec-Fetch-Site");
        boolean sameOrigin = origin != null ? publicOrigin.equals(origin) : "same-origin".equals(site);
        if (!sameOrigin || (site != null && !"same-origin".equals(site))) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return false;
        }
        return true;
    }

    void forward(HttpServletRequest request, HttpServletResponse response, String servicePath, String path, Route route)
            throws IOException {
        String suffix = path.substring(servicePath.length());
        if (!safePath(suffix)) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            return;
        }
        String query = querySuffix(request.getQueryString());
        if (suffix.isEmpty()) {
            response.setStatus(308);
            response.setHeader("Location", request.getContextPath() + servicePath + "/" + query);
            return;
        }
        try {
            URI base = upstream(route.serviceUrl());
            URI target = URI.create(base + suffix + query);
            if (target.getRawFragment() != null) throw new IllegalArgumentException("Invalid proxy request target");
            var builder = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(30))
                    .method(request.getMethod(), body(request));
            Set<String> requestConnectionHeaders = connectionHeaders(Collections.list(request.getHeaders("Connection")));
            for (String header : Collections.list(request.getHeaderNames())) {
                String lower = header.toLowerCase(Locale.ROOT);
                if (REQUEST_HEADERS.contains(lower) && !requestConnectionHeaders.contains(lower)) {
                    Collections.list(request.getHeaders(header)).forEach(value -> builder.header(header, value));
                }
            }
            String prefix = request.getContextPath() + servicePath;
            builder.header("X-Forwarded-Prefix", prefix);
            var result = send(builder, new Upstream(route.applicationId(), route.serviceUrl()), base, prefix,
                    READ_METHODS.contains(request.getMethod()));
            try (var content = result.body()) {
                String location = result.headers().firstValue("Location")
                        .map(value -> localLocation(base, target, request.getContextPath() + servicePath, value))
                        .orElse(null);
                Set<String> responseConnectionHeaders = connectionHeaders(result.headers().allValues("Connection"));
                response.setStatus(result.statusCode());
                if (location != null) response.setHeader("Location", location);
                result.headers().map().forEach((header, values) -> {
                    String lower = header.toLowerCase(Locale.ROOT);
                    if (RESPONSE_HEADERS.contains(lower) && !responseConnectionHeaders.contains(lower)) {
                        values.forEach(value -> response.addHeader(header, value));
                    }
                });
                if (!"HEAD".equals(request.getMethod())) content.transferTo(response.getOutputStream());
            }
        } catch (HttpTimeoutException failure) {
            response.setStatus(HttpServletResponse.SC_GATEWAY_TIMEOUT);
        } catch (IOException | IllegalArgumentException failure) {
            if (response.isCommitted() && failure instanceof IOException io) throw io;
            response.setStatus(HttpServletResponse.SC_BAD_GATEWAY);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            response.setStatus(HttpServletResponse.SC_BAD_GATEWAY);
        }
    }

    private HttpResponse<InputStream> send(HttpRequest.Builder request, Upstream upstream, URI base, String prefix,
                                           boolean readOnly) throws IOException, InterruptedException {
        var version = protocols.getIfPresent(upstream);
        if (version == null) version = negotiateProtocol(base, prefix);
        HttpResponse<InputStream> result;
        try {
            result = client.send(request.version(version).build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException failure) {
            if (version != HTTP_2) throw failure;
            protocols.asMap().remove(upstream, HTTP_2);
            if (!readOnly) throw failure;
            result = client.send(request.version(HTTP_1_1).build(), HttpResponse.BodyHandlers.ofInputStream());
        }
        if (protocols.getIfPresent(upstream) != result.version()) {
            protocols.put(upstream, result.version());
        }
        return result;
    }

    private HttpClient.Version negotiateProtocol(URI base, String prefix) throws InterruptedException {
        // Probe with HEAD so a stalled h2c upgrade cannot cause a write to be sent twice.
        var probe = HttpRequest.newBuilder(URI.create(base + "/"))
                .version(HTTP_2).timeout(PROTOCOL_PROBE_TIMEOUT)
                .header("X-Forwarded-Prefix", prefix)
                .method("HEAD", HttpRequest.BodyPublishers.noBody()).build();
        try {
            return client.send(probe, HttpResponse.BodyHandlers.discarding()).version();
        } catch (IOException upgradeFailed) {
            return HTTP_1_1;
        }
    }

    private static HttpRequest.BodyPublisher body(HttpServletRequest request) {
        long length = request.getContentLengthLong();
        if (READ_METHODS.contains(request.getMethod()) || length == 0)
            return HttpRequest.BodyPublishers.noBody();
        var publisher = HttpRequest.BodyPublishers.ofInputStream(() -> {
            try {
                return request.getInputStream();
            } catch (IOException unreadable) {
                throw new UncheckedIOException(unreadable);
            }
        });
        return length > 0 ? HttpRequest.BodyPublishers.fromPublisher(publisher, length) : publisher;
    }

    private static Set<String> connectionHeaders(java.util.List<String> values) {
        return values.stream().flatMap(value -> Arrays.stream(value.split(",")))
                .map(value -> value.strip().toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
    }

    private static String localLocation(URI base, URI requested, String mount, String value) {
        URI location = requested.resolve(value).normalize();
        String path = location.getRawPath();
        String basePath = base.getRawPath();
        if (!origin(base).equals(origin(location)) || !safePath(path)
                || !(path.equals(basePath) || path.startsWith(basePath + "/"))) {
            throw new IllegalArgumentException("Proxy redirect leaves the application service path");
        }
        String suffix = path.substring(basePath.length());
        return mount + (suffix.isEmpty() ? "/" : suffix) + querySuffix(location.getRawQuery())
                + (location.getRawFragment() == null ? "" : "#" + location.getRawFragment());
    }

    static String origin(URI uri) {
        String scheme = uri.getScheme();
        String host = uri.getHost();
        int port = uri.getPort();
        boolean https = "https".equalsIgnoreCase(scheme);
        if ((!https && !"http".equalsIgnoreCase(scheme)) || host == null || uri.getRawUserInfo() != null
                || port == 0 || port > 65535) {
            throw new IllegalArgumentException("请输入有效的 HTTP 或 HTTPS 转发目标");
        }
        return scheme.toLowerCase(Locale.ROOT) + "://" + host.toLowerCase(Locale.ROOT)
                + (port == -1 || port == (https ? 443 : 80) ? "" : ":" + port);
    }

    private static boolean safePath(String path) {
        return path != null && !path.contains("//") && !path.contains("\\") && !path.contains(";")
                && !path.toLowerCase(Locale.ROOT).matches(".*%(?:2e|2f|3b|5c|25|0[0-9a-f]|1[0-9a-f]|7f).*")
                && Arrays.stream(path.split("/")).noneMatch(segment -> ".".equals(segment) || "..".equals(segment));
    }

    private static String querySuffix(String query) {
        return query == null ? "" : "?" + query;
    }

    private record Upstream(String applicationId, String serviceUrl) {}

    record Route(String applicationId, String serviceUrl, boolean member) {}
}
