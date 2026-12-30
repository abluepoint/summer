package com.abluepoint.summer.plugin.spi;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Only immutable values from the bootstrap loader can cross the plugin boundary. */
public record PluginResult(Map<String, ?> values) {
    public PluginResult {
        values = copy(values);
    }

    public static Object copyJson(Object value) {
        return freeze(value, 0);
    }

    @SuppressWarnings("unchecked")
    static Map<String, ?> copy(Map<String, ?> values) {
        return (Map<String, ?>) freeze(java.util.Objects.requireNonNull(values), 0);
    }

    private static Object freeze(Object value, int depth) {
        if (depth > 32) throw new IllegalArgumentException("Nested plugin value exceeds limit");
        if (value instanceof Map<?, ?> map) {
            var result = new LinkedHashMap<String, Object>();
            map.forEach((key, item) -> result.put((String) java.util.Objects.requireNonNull(key), freeze(item, depth + 1)));
            return Collections.unmodifiableMap(result);
        }
        if (value instanceof List<?> list) return list.stream().map(item -> freeze(item, depth + 1)).toList();
        if (value == null || value instanceof String || value instanceof Boolean || value instanceof Long
                || value instanceof Integer || value instanceof Double d && Double.isFinite(d)
                || value.getClass() == java.math.BigDecimal.class) return value;
        throw new IllegalArgumentException("Unsupported plugin value");
    }
}
