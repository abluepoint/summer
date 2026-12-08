package com.abluepoint.summer.sample.development;

import static com.abluepoint.summer.sample.development.AgentRuntime.ModelCatalog;
import static com.abluepoint.summer.sample.development.AgentRuntime.ModelOption;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reads model metadata from the same App Server profile that executes turns. */
final class CodexModelCatalog {
    private ModelCatalog cached = ModelCatalog.EMPTY;
    private long expires;

    synchronized ModelCatalog read(ProcessBuilder builder) {
        if (expires != 0 && System.nanoTime() - expires < 0) return cached;
        try (var rpc = new CodexQueries(builder)) {
            var config = rpc.call("config/read", Map.of("includeLayers", false)).path("config");
            String model = config.path("model").asString(null);
            String effort = config.path("model_reasoning_effort").asString(null);
            var options = new LinkedHashMap<String, ModelOption>();
            var cursors = new HashSet<String>();
            var params = new HashMap<String, Object>(Map.of("limit", 100, "includeHidden", false));
            while (true) {
                var page = rpc.call("model/list", params);
                if (!page.path("data").isArray()) throw new IOException("Invalid model list");
                for (var item : page.path("data")) {
                    String id = item.path("model").asString("");
                    if (id.isBlank()) continue;
                    var efforts = new ArrayList<String>();
                    for (var entry : item.path("supportedReasoningEfforts")) {
                        String level = entry.path("reasoningEffort").asString("");
                        if (!level.isBlank()) efforts.add(level);
                    }
                    boolean supportsFast = false;
                    for (var tier : item.path("serviceTiers")) {
                        if ("priority".equals(tier.path("id").asString(""))) {
                            supportsFast = true;
                            break;
                        }
                    }
                    options.put(id, new ModelOption(id, item.path("displayName").asString(id), List.copyOf(efforts),
                            item.path("defaultReasoningEffort").asString(null), supportsFast));
                    if (model == null && item.path("isDefault").asBoolean(false)) model = id;
                }
                String cursor = page.path("nextCursor").asString(null);
                if (cursor == null || cursor.isEmpty()) break;
                if (!cursors.add(cursor)) throw new IOException("Repeated model list cursor");
                params.put("cursor", cursor);
            }
            if (model != null && !options.containsKey(model)) {
                options.put(model, new ModelOption(model, model, effort == null ? List.of() : List.of(effort), effort));
            }
            cached = new ModelCatalog(List.copyOf(options.values()), model, effort);
            expires = System.nanoTime() + Duration.ofMinutes(2).toNanos();
        } catch (IOException unavailable) {
            expires = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        return cached;
    }
}
