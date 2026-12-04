package com.abluepoint.summer.sample.authorization;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;

import java.io.IOException;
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

@Component
final class ApplicationProxy {
    static final String PREFIX = "/apps/";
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

    void forward(HttpServletRequest request, HttpServletResponse response, String servicePath, String path, String serviceUrl)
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
            URI base = upstream(serviceUrl);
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
            builder.header("X-Forwarded-Prefix", request.getContextPath() + servicePath);
            var result = client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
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

    record Route(String serviceUrl, boolean member) {}
}
