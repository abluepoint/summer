package com.abluepoint.summer.sample.development;

import com.abluepoint.summer.sample.development.AgentRuntime.ModelCatalog;
import com.abluepoint.summer.sample.development.AgentRuntime.ModelOption;
import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** A native catalog belongs to one authenticated connection, never to a provider name. */
final class NativeModelCatalog {
    private ModelCatalog cached = ModelCatalog.EMPTY;
    private UUID session;
    private long expires;

    synchronized ModelCatalog read(RemoteCodexChannel channel) {
        var current = channel.modelSession();
        if (current == null) return ModelCatalog.EMPTY;
        if (current.equals(session) && System.nanoTime() - expires < 0) return cached;
        try (var rpc = CodexQueries.connectorQuery(channel::open, Duration.ofSeconds(12))) {
            var result = decode(rpc.call("summer/agent/models", Map.of()));
            if (!current.equals(channel.modelSession())) return ModelCatalog.EMPTY;
            session = current;
            cached = result;
            // ACP may initially expose just the configured default. Let the
            // page recheck that response without caching it for two minutes.
            boolean defaultOnly = result.options().size() == 1 && result.options().getFirst().efforts().isEmpty();
            expires = System.nanoTime() + (defaultOnly ? Duration.ofSeconds(3) : Duration.ofMinutes(2)).toNanos();
            return result;
        } catch (IOException unavailable) {
            // Older bridges still support execution with their own default settings.
            return ModelCatalog.EMPTY;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return ModelCatalog.EMPTY;
        }
    }

    static ModelCatalog decode(JsonNode result) throws IOException {
        var rows = result.path("options");
        if (!rows.isArray() || rows.isEmpty() || rows.size() > 128) throw new IOException("Invalid model catalog");
        var options = new LinkedHashMap<String, ModelOption>();
        for (var row : rows) {
            String id = row.path("model").asString("");
            String label = row.path("displayName").asString("");
            var levels = row.path("efforts");
            if (id.isBlank() || id.length() > 256 || id.chars().anyMatch(Character::isISOControl)
                    || label.isBlank() || label.length() > 256 || label.chars().anyMatch(Character::isISOControl)
                    || !levels.isArray() || levels.size() > 16)
                throw new IOException("Invalid native model");
            var efforts = levels.valueStream().filter(JsonNode::isString).map(JsonNode::asString)
                    .filter(level -> level.matches("[a-z][a-z0-9_-]{0,31}")).distinct().toList();
            String level = row.path("defaultEffort").asString("");
            options.putIfAbsent(id, new ModelOption(id, label, efforts, efforts.contains(level) ? level : null));
        }
        var selected = options.get(result.path("defaultModel").asString(""));
        return new ModelCatalog(java.util.List.copyOf(options.values()),
                selected == null ? null : selected.model(), selected == null ? null : selected.defaultEffort());
    }
}
