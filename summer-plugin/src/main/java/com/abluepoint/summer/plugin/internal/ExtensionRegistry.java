package com.abluepoint.summer.plugin.internal;

import com.abluepoint.summer.plugin.api.ExtensionPoint;
import com.abluepoint.summer.plugin.api.ExtensionPoint.Key;
import com.abluepoint.summer.plugin.api.PluginDataResource;
import com.abluepoint.summer.plugin.api.PluginConfigurationRead;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import tools.jackson.databind.JsonNode;

import java.util.*;

import static com.abluepoint.summer.plugin.internal.ArtifactStore.*;

/** Fixed for the life of a node. Validation owns no bundles, streams or live extension handles. */
final class ExtensionRegistry {
    @FunctionalInterface interface Plan {
        ExtensionPoint.Prepared prepare(PluginSnapshot owner);
    }
    @FunctionalInterface interface Assets {
        String digest(String pageId, JsonNode page, String field, String suffix) throws Exception;
    }
    record Checked(PluginSnapshot snapshot, List<Plan> plans) {}

    @FunctionalInterface private interface Validator {
        void validate(Draft draft, JsonNode entries) throws Exception;
    }

    private final Map<Key, Validator> validators = new LinkedHashMap<>();

    ExtensionRegistry(Collection<? extends ExtensionPoint<?>> additional) {
        // Dependencies precede consumers, irrespective of the JSON property order.
        register(new Key("summer.http.endpoint", 1), Draft::http);
        register(new Key("summer.ui.menu", 1), Draft::menus);
        register(new Key("summer.data.resource", 1), (draft, entries) -> PluginDataResource.parse(draft.document));
        register(new Key("summer.data.resource", 2), (draft, entries) -> PluginDataResource.parse(draft.document));
        register(new Key("summer.configuration.read", 1), (draft, entries) -> PluginConfigurationRead.parse(draft.document));
        register(new Key("summer.cache.detail", 1), (draft, entries) ->
                com.abluepoint.summer.plugin.api.PluginDetail.parse(draft.document));
        register(new Key("summer.file.attachment", 1), (draft, entries) ->
                com.abluepoint.summer.plugin.api.PluginFileGrant.parse(draft.document));
        register(new Key("summer.task.handler", 1), (draft, entries) ->
                com.abluepoint.summer.plugin.api.PluginTaskDefinition.parse(draft.document));
        for (var point : additional) register(point.key(), (draft, entries) -> draft.add(point, entries));
    }

    private void register(Key key, Validator validator) {
        if (validators.putIfAbsent(Objects.requireNonNull(key), validator) != null)
            throw new IllegalArgumentException("Duplicate extension point: " + key);
    }

    Checked check(JsonNode doc, String document, Assets assets) throws Exception {
        var extensions = doc.path("extensions");
        require(extensions.isObject(), "Expected extension object");
        var draft = new Draft(doc, document, assets);
        var names = new HashSet<>(extensions.propertyNames());
        var present = new LinkedHashMap<Key, JsonNode>();
        for (var registered : validators.keySet()) {
            String key = registered.toString();
            if (!names.remove(key)) continue;
            var entries = extensions.get(key);
            require(entries.isArray(), "Expected declaration list: " + key);
            var ids = new HashSet<String>();
            for (var entry : entries) {
                String id = text(entry, "id");
                require(id.matches("[a-zA-Z][a-zA-Z0-9_-]{0,79}"), "Invalid contribution ID");
                require(ids.add(id), "Duplicate contribution: " + key);
            }
            present.put(registered, entries);
        }
        require(names.isEmpty(), "Unknown extension name or major version");
        for (var point : present.entrySet()) validators.get(point.getKey()).validate(draft, point.getValue());
        require(!draft.pages.isEmpty() || !draft.operations.isEmpty() || !draft.plans.isEmpty()
                        || extensions.has(com.abluepoint.summer.plugin.api.PluginTaskDefinition.KEY),
                "No plugin contributions");
        var snapshot = new PluginSnapshot(draft.pluginId, text(doc, "displayName"), draft.domain,
                document, draft.operations.keySet(), draft.pages, Map.of());
        return new Checked(snapshot, List.copyOf(draft.plans));
    }

    private static final class Draft {
        final JsonNode doc;
        final String document;
        final String pluginId;
        final String domain;
        final Assets assets;
        final Map<String, String> operations = new LinkedHashMap<>();
        final Map<String, PluginSnapshot.Page> pages = new HashMap<>();
        final List<Plan> plans = new ArrayList<>();

        Draft(JsonNode doc, String document, Assets assets) {
            this.doc = doc;
            this.document = document;
            this.pluginId = text(doc, "pluginId");
            this.domain = text(doc, "domain");
            this.assets = assets;
        }

        void http(JsonNode entries) {
            for (var entry : entries) operations.put(text(entry, "id"), entry.path("method").asString(""));
        }

        void menus(JsonNode entries) throws Exception {
            if (!entries.isEmpty()) compatible(text(doc, "uiSdkRange"));
            for (var menu : entries) {
                String id = text(menu, "id");
                var page = menu.path("page");
                require("react-esm.v1".equals(text(page, "kind")), "Unsupported UI module");
                if (page.has("endpoints")) {
                    var referenced = new HashSet<String>();
                    require(page.get("endpoints").isArray(), "Expected UI operations");
                    for (var op : page.get("endpoints"))
                        require(op.isString() && operations.containsKey(op.asString()) && referenced.add(op.asString()),
                                "Duplicate or undeclared UI operation");
                }
                String module = assets.digest(id, page, "module", ".mjs");
                String style = page.has("style") ? assets.digest(id, page, "style", ".css") : null;
                pages.put(id, new PluginSnapshot.Page(module, style));
            }
        }

        <T> void add(ExtensionPoint<T> point, JsonNode entries) {
            require(!entries.isEmpty(), "Empty extension declaration");
            var methods = Map.copyOf(operations);
            for (var entry : entries) {
                var input = new ExtensionPoint.Contribution(pluginId, domain, text(entry, "id"),
                        entry.toString(), methods);
                T contribution = Objects.requireNonNull(point.validate(input), "Invalid extension contribution");
                plans.add(owner -> point.prepare(owner, contribution));
            }
        }
    }
}
