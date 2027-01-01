package com.abluepoint.summer.plugin.api;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.*;

/** The same closed schema is checked at packaging, inspection, save and dispatch. */
public record PluginTaskDefinition(String id, String name, String description, String handler,
                                   List<Parameter> parameters) {
    public static final String KEY = "summer.task.handler@1";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> RESERVED = Set.of("constructor", "prototype", "tenantId",
            "enterpriseId", "taskId", "idempotencyKey", "installId", "pluginId", "revision");
    public enum Kind { TEXT, INTEGER, BOOLEAN, SELECT, DATE }
    public record Choice(String value, String label) {}
    public record Parameter(String key, String label, Kind type, boolean required, Object defaultValue,
                            Integer min, Integer max, Integer maxLength, List<Choice> options, String description) {
        Object validate(Object value) {
            String error = "Invalid task parameter: " + key;
            switch (type) {
                case TEXT -> check(value instanceof String s && (!required || !s.isBlank())
                        && s.length() <= maxLength, error);
                case INTEGER -> {
                    check(value instanceof Integer || value instanceof Long, error);
                    long n = ((Number)value).longValue();
                    check(n >= min && n <= max, error);
                    return (int)n;
                }
                case BOOLEAN -> check(value instanceof Boolean, error);
                case DATE -> {
                    check(value instanceof String s && s.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"), error);
                    try { check(java.time.LocalDate.parse((String) value).getYear() > 0, error); }
                    catch (java.time.format.DateTimeParseException invalid) { throw new IllegalArgumentException(error); }
                }
                case SELECT -> check(options.stream().anyMatch(c -> c.value().equals(value)), error);
            }
            return value;
        }
    }

    public Map<String,Object> normalize(Map<String,Object> input) {
        var args = input == null ? Map.<String,Object>of() : input;
        Map<String,Object> values = new LinkedHashMap<>();
        int consumed = 0;
        for (var p : parameters) {
            boolean supplied = args.containsKey(p.key());
            if (supplied) consumed++;
            var value = supplied ? args.get(p.key()) : p.defaultValue();
            if (!supplied && value == null) {
                check(!p.required(), "Missing task parameter: " + p.key());
                continue;
            }
            values.put(p.key(), p.validate(value));
        }
        check(consumed == args.size(), "Unknown task parameter");
        return Collections.unmodifiableMap(values);
    }

    public static List<PluginTaskDefinition> parse(String document) {
        var doc = JSON.readTree(document);
        var entries = doc.path("extensions").get(KEY);
        if (entries == null) return List.of();
        check("PLATFORM".equals(doc.path("domain").asString("")) && "spring-mvc".equals(doc.path("backend").asString("")),
                "Task handlers require a platform Spring plugin");
        check(entries.isArray() && !entries.isEmpty() && entries.size() <= 64, "Invalid task declarations");
        Set<String> components = new HashSet<>(), ids = new HashSet<>();
        for (var type : doc.path("components")) components.add(type.asString());
        List<PluginTaskDefinition> result = new ArrayList<>();
        for (var item : entries) {
            fields(item, "id","name","description","handler","parameters");
            var id = text(item,"id",80);
            var handler = text(item,"handler",240);
            check(id.matches("[a-zA-Z][a-zA-Z0-9_-]{0,79}") && ids.add(id), "Invalid or duplicate task ID");
            check(components.contains(handler), "Task handler must be a declared plugin component");
            var specs = item.path("parameters");
            check(specs.isArray() && specs.size() <= 32, "Expected task parameter definitions");
            Set<String> keys = new HashSet<>();
            List<Parameter> params = new ArrayList<>();
            for (var spec : specs) {
                var p = parameter(spec);
                check(keys.add(p.key()), "Duplicate task parameter");
                params.add(p);
            }
            result.add(new PluginTaskDefinition(id,text(item,"name",100),description(item),handler,List.copyOf(params)));
        }
        return List.copyOf(result);
    }

    private static Parameter parameter(JsonNode spec) {
        var key = text(spec,"key",64);
        check(key.matches("[A-Za-z][A-Za-z0-9_]{0,63}") && !RESERVED.contains(key), "Invalid task parameter key");
        var kind = Kind.valueOf(text(spec,"type",16));
        var allowed = new HashSet<>(Set.of("key","label","type","required","defaultValue","description"));
        Integer min=null, max=null, length=null;
        List<Choice> options=new ArrayList<>();
        switch (kind) {
            case INTEGER -> {
                allowed.addAll(Set.of("min","max"));
                min = integer(spec,"min",Integer.MIN_VALUE);
                max = integer(spec,"max",Integer.MAX_VALUE);
                check(min <= max,"Inverted task bounds");
            }
            case TEXT -> {
                allowed.add("maxLength");
                length = integer(spec,"maxLength",255);
                check(length >= 1 && length <= 4096, "Invalid text limit");
            }
            case SELECT -> {
                allowed.add("options");
                var items=spec.path("options");
                check(items.isArray() && !items.isEmpty() && items.size()<=100,"Invalid task options");
                Set<String> values = new HashSet<>();
                for (var option : items) {
                    fields(option,"value","label");
                    var value=text(option,"value",100);
                    check(values.add(value),"Duplicate task option");
                    options.add(new Choice(value,text(option,"label",100)));
                }
            }
            case BOOLEAN, DATE -> { }
        }
        check(allowed.containsAll(spec.propertyNames()),"Unknown or incompatible task field");
        check(!spec.has("required") || spec.get("required").isBoolean(),"Invalid required flag");
        Object initial=null;
        if (spec.has("defaultValue")) {
            var value=spec.get("defaultValue");
            check(!value.isNull() && value.isValueNode(),"Expected scalar task default");
            initial=JSON.treeToValue(value,Object.class);
        }
        var p = new Parameter(key,text(spec,"label",100),kind,spec.path("required").asBoolean(false),
                initial,min,max,length,List.copyOf(options),description(spec));
        if (initial!=null) p.validate(initial);
        return p;
    }

    private static String description(JsonNode item) {
        return item.has("description") ? text(item,"description",500) : "";
    }
    private static int integer(JsonNode item,String key,int fallback) {
        if (!item.has(key)) return fallback;
        var v=item.get(key);
        check(v.isIntegralNumber() && v.canConvertToInt(),"Expected integer bound");
        return v.asInt();
    }
    private static String text(JsonNode item,String key,int max) {
        var v=item.path(key);
        check(v.isString() && !v.asString().isBlank() && v.asString().length()<=max,"Invalid task field: "+key);
        return v.asString();
    }
    private static void fields(JsonNode item,String... names) {
        check(item.isObject() && Set.of(names).containsAll(item.propertyNames()),"Invalid task declaration fields");
    }
    private static void check(boolean valid,String message) {
        if (!valid) throw new IllegalArgumentException(message);
    }
}
