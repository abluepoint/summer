package com.abluepoint.summer.plugin.api;

import tools.jackson.databind.json.JsonMapper;
import java.util.*;

import static com.abluepoint.summer.plugin.api.PluginDetail.text;

/** One separately authorized operation on a file belonging to an explicitly scoped detail. */
public record PluginFileGrant(String id, PluginDetail detail, String category, Action action) {
    public static final String KEY = "summer.file.attachment@1";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public enum Action {
        UPLOAD("POST"), LINK("POST"), LIST("GET"), DOWNLOAD("GET"), DELETE("DELETE");
        private final String verb;
        Action(String verb) {this.verb=verb;}
        public boolean needsReference() { return this != UPLOAD && this != LIST; }
    }

    public String canonical() { return String.join(":",category,action.name(),detail.canonical()); }

    public static Map<String,PluginFileGrant> parse(String document) {
        var ext = JSON.readTree(document).path("extensions");
        if (!ext.has(KEY)) return Map.of();
        var declarations = ext.path(KEY);
        require(declarations.isArray() && !declarations.isEmpty() && declarations.size() <= 64);
        var details = PluginDetail.parse(document);
        var tables = PluginDataResource.parse(document);
        var grants = new LinkedHashMap<String,PluginFileGrant>();
        var actions = new HashMap<String,EnumSet<Action>>();
        for (var item : declarations) {
            require(item.propertyNames().equals(Set.of("id","category","detail","action")));
            var id = text(item,"id");
            var category = text(item,"category");
            var detail = details.get(text(item,"detail"));
            require(category.matches("[a-z][a-z0-9-]{1,63}") && detail != null && !details.containsKey(id));
            var action = Action.valueOf(text(item,"action"));
            require(actions.computeIfAbsent(detail.id()+":"+category,ignored -> EnumSet.noneOf(Action.class)).add(action));
            PluginDetail.resource(tables,detail.resource(),id);
            // File transfers are authorized separately, outside the plugin JDBC transaction.
            // Never combine a transfer and a journaled business mutation in the same endpoint.
            require(tables.stream().noneMatch(table -> table.write().contains(id)));
            var route = PluginDetail.operation(ext,id);
            require(text(route,"method").equals(action.verb));
            var fields = route.path("fields");
            require(fields.isArray() && fields.size() == (action == Action.LIST ? 1 : 2));
            boolean complete = action == Action.LIST;
            for (var field : fields) {
                if (field.path("param").asString("").equals("id")) continue;
                require(field.path("required").asBoolean(true) && !field.path("nullable").asBoolean(false));
                if (action == Action.UPLOAD) {
                    require(text(route,"consumes").equals("application/json") && text(field,"param").equals("name")
                            && text(field,"source").equals("JSON") && text(field,"style").equals("pluginName"));
                } else {
                    require(action.needsReference() && text(field,"param").equals("reference")
                            && text(field,"source").equals("PATH") && text(field,"style").equals("pluginRecordId"));
                }
                complete = true;
            }
            require(complete && grants.putIfAbsent(id,new PluginFileGrant(id,detail,category,action)) == null);
        }
        require(actions.values().stream().allMatch(set -> set.equals(EnumSet.allOf(Action.class))));
        return Map.copyOf(grants);
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalArgumentException("Invalid plugin file operation");
    }
}
