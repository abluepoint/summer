package com.abluepoint.summer.sample.development;

import static com.abluepoint.summer.sample.development.AgentRuntime.ModelCatalog;
import static com.abluepoint.summer.sample.development.AgentRuntime.ModelOption;
import static com.abluepoint.summer.sample.development.AgentRuntime.ServiceTier;

import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Reads model metadata from the same App Server profile that executes turns. */
final class CodexModelCatalog {
    private ModelCatalog cached = ModelCatalog.EMPTY;
    private UUID connection;
    private long expires;

    ModelCatalog read(CodexConnection.Open open) { return read(open, null); }

    synchronized ModelCatalog read(CodexConnection.Open open, UUID session) {
        if (!Objects.equals(connection, session)) {
            connection = session;
            cached = ModelCatalog.EMPTY;
            expires = 0;
        }
        if (expires != 0 && System.nanoTime() - expires < 0) return cached;
        try (var rpc = new CodexQueries(open)) {
            var config = rpc.call("config/read", Map.of("includeLayers", false)).path("config");
            String model = config.path("model").asString(null);
            String effort = config.path("model_reasoning_effort").asString(null);
            String fallback = null;
            var options = new LinkedHashMap<String, ModelOption>();
            var cursors = new HashSet<String>();
            var params = new HashMap<String, Object>(Map.of("limit", 100, "includeHidden", false));
            while (true) {
                var page = rpc.call("model/list", params);
                if (!page.path("data").isArray()) throw new IOException("Invalid model list");
                for (var item : page.path("data")) {
                    String id = item.path("model").asString("");
                    if (!valid(id) || item.path("hidden").asBoolean(false)) continue;
                    options.put(id, option(id, item));
                    if (fallback == null && item.path("isDefault").asBoolean(false)) fallback = id;
                }
                String cursor = page.path("nextCursor").asString(null);
                if (cursor == null || cursor.isEmpty()) break;
                if (!cursors.add(cursor)) throw new IOException("Repeated model list cursor");
                params.put("cursor", cursor);
            }
            // Configuration supplies preferences, not extra models or levels.
            if (!options.containsKey(model)) model = fallback;
            var selected = options.get(model);
            if (selected == null) effort = null;
            else if (effort == null || !selected.efforts().contains(effort)) effort = selected.defaultEffort();
            cached = new ModelCatalog(List.copyOf(options.values()), model, effort);
            expires = System.nanoTime() + Duration.ofMinutes(2).toNanos();
        } catch (IOException unavailable) {
            expires = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        return cached;
    }

    private static boolean valid(String id) {
        return !id.isBlank() && id.length() <= 256 && id.chars().noneMatch(Character::isISOControl);
    }

    static ModelOption option(String id, JsonNode item) {
        var efforts = new LinkedHashSet<String>();
        for (var entry : item.path("supportedReasoningEfforts")) {
            String level = entry.path("reasoningEffort").asString("");
            if (valid(level)) efforts.add(level);
        }
        var tiers = new LinkedHashMap<String, ServiceTier>();
        for (var tier : item.path("serviceTiers")) {
            String key = tier.path("id").asString("");
            if (!valid(key)) continue;
            String name = tier.path("name").asString("");
            tiers.putIfAbsent(key, new ServiceTier(key, name.isBlank() ? key : name, tier.path("description").asString("")));
        }
        String effort = item.path("defaultReasoningEffort").asString(null);
        String tier = item.path("defaultServiceTier").asString(null);
        String displayName = item.path("displayName").asString("");
        return new ModelOption(id, displayName.isBlank() ? id : displayName, List.copyOf(efforts),
                efforts.contains(effort) ? effort : null, List.copyOf(tiers.values()),
                tiers.containsKey(tier) || "default".equals(tier) ? tier : null);
    }
}
