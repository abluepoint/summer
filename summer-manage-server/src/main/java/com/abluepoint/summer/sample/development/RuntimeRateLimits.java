package com.abluepoint.summer.sample.development;

import static com.abluepoint.summer.sample.development.AgentRuntime.*;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** One reader per authenticated runtime. Never query limits while building the session index. */
final class RuntimeRateLimits {
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private UUID session;
    private RateLimits cached;
    private long expires;

    synchronized RateLimits read(CodexConnection.Open open, Provider provider, UUID connection) throws IOException {
        if (provider == Provider.DEEPSEEK_HARNESS) return RateLimits.EMPTY;
        if (cached != null && Objects.equals(connection, session) && System.nanoTime() - expires < 0
                && cached.windows().stream().noneMatch(w -> w.resetsAt() != null && w.resetsAt() <= Instant.now().getEpochSecond()))
            return cached;
        boolean codex = provider == Provider.CODEX_APP_SERVER;
        try (var rpc = codex ? new CodexQueries(open, TIMEOUT, false) : CodexQueries.connectorQuery(open, TIMEOUT)) {
            var result = codex ? codex(rpc.call("account/rateLimits/read", Map.of("excludeResetCreditDetails", true)))
                    : claude(rpc.call("summer/agent/rateLimits", Map.of()));
            session = connection;
            cached = result;
            expires = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            return result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        }
    }

    static RateLimits codex(JsonNode result) {
        var primary = result.path("rateLimits");
        var buckets = new LinkedHashMap<String, JsonNode>();
        String id = Objects.requireNonNullElse(label(primary.path("limitId")), "codex");
        if (primary.isObject()) buckets.put(id, primary);
        // The single-bucket field normally mirrors one entry in the newer multi-bucket response.
        for (var entry : result.path("rateLimitsByLimitId").properties()) {
            if (buckets.size() >= 64) break;
            var row = entry.getValue();
            if (row.isObject() && valid(entry.getKey())) buckets.put(entry.getKey(), row);
        }
        var windows = new ArrayList<RateWindow>();
        for (var entry : buckets.entrySet()) {
            var row = entry.getValue();
            String name = label(row.path("limitName"));
            if (name == null && !"codex".equals(entry.getKey())) name = entry.getKey();
            add(windows, name, row.path("primary"));
            add(windows, name, row.path("secondary"));
        }
        var account = buckets.getOrDefault(id, primary);
        String plan = label(account.path("planType"));
        var credits = account.path("credits").isObject() ? account.path("credits") : primary.path("credits");
        String balance = label(credits.path("balance"));
        if (balance != null && !balance.matches("-?[0-9]+([.][0-9]+)?")) balance = null;
        var count = result.path("rateLimitResetCredits").path("availableCount");
        return new RateLimits(plan == null ? label(primary.path("planType")) : plan, windows,
                balance, credits.path("unlimited").isBoolean() && credits.path("unlimited").asBoolean(),
                count.isIntegralNumber() && count.canConvertToInt() && count.asInt() > 0 ? count.asInt() : null);
    }

    static RateLimits claude(JsonNode result) {
        var windows = new ArrayList<RateWindow>();
        for (var row : result.path("windows")) {
            if (windows.size() >= 64) break;
            add(windows, label(row.path("name")), row);
        }
        return new RateLimits(label(result.path("planType")), windows.stream().distinct().toList(), null, false, null);
    }

    private static void add(List<RateWindow> windows, String name, JsonNode row) {
        var used = row.path("usedPercent");
        if (!used.isNumber() || !Double.isFinite(used.asDouble()) || used.asDouble() < 0 || used.asDouble() > 100) return;
        var mins = row.path("windowDurationMins");
        Long duration = mins.isIntegralNumber() && mins.canConvertToInt() && mins.asInt() > 0 ? mins.asLong() : null;
        windows.add(new RateWindow(name, duration, 100 - used.asDouble(), reset(row.path("resetsAt"))));
    }

    private static Long reset(JsonNode value) {
        long seconds;
        if (value.isIntegralNumber() && value.canConvertToLong()) seconds = value.asLong();
        else if (value.isString() && value.asString().length() <= 64) {
            try { seconds = Instant.parse(value.asString()).getEpochSecond(); }
            catch (DateTimeParseException invalid) { return null; }
        } else return null;
        return seconds > 0 && seconds <= 253402300799L ? seconds : null;
    }

    private static String label(JsonNode value) {
        return value.isString() && valid(value.asString()) ? value.asString().strip() : null;
    }

    private static boolean valid(String value) {
        return value.length() <= 128 && !value.isBlank() && value.chars().noneMatch(Character::isISOControl);
    }
}
