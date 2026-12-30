package com.abluepoint.summer.plugin.spring.api;

import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.spring.internal.data.SchemaEvolution;
import java.util.List;
import java.util.Map;

/** Host-only physical inspection of a stopped, previously installed application. */
public final class PluginSchema {
    private PluginSchema() {}

    public record Step(String kind, String table, String column, String type, long rows) {}
    public record Row(String pluginId, String resource, String tenant, String id) {}
    public record Assignment(String owner, String department) {
        public Assignment {
            if (owner == null || owner.isBlank() || owner.length() > 128
                    || department == null || department.isBlank() || department.length() > 64)
                throw new IllegalArgumentException("Incomplete plugin ownership");
        }
    }
    /** A reviewed host mapping. Missing information must return null, never a default administrator. */
    @FunctionalInterface public interface Ownership {
        Assignment resolve(Row row);
    }

    public record Plan(List<String> tables, List<Step> steps, String problem, Map<String, String> ownershipProofs) {
        public Plan(List<String> tables, List<Step> steps, String problem) {
            this(tables, steps, problem, Map.of());
        }
        public Plan {
            tables = List.copyOf(tables);
            steps = List.copyOf(steps);
            ownershipProofs = java.util.Collections.unmodifiableMap(new java.util.TreeMap<>(ownershipProofs));
        }
        public boolean executable() { return problem == null; }
    }

    public static Plan inspect(PluginDatabase database, PluginSnapshot current, PluginSnapshot target) {
        return inspect(database, current, target, row -> null);
    }

    public static Plan inspect(PluginDatabase database, PluginSnapshot current, PluginSnapshot target, Ownership owners) {
        return SchemaEvolution.inspect(database, current, target, owners);
    }

    /** Only a matching, newly recomputed plan can be applied. Never executes SQL supplied by a caller. */
    public static void apply(PluginDatabase database, PluginSnapshot current, PluginSnapshot target, Plan expected) {
        apply(database, current, target, expected, row -> null);
    }

    public static void apply(PluginDatabase database, PluginSnapshot current, PluginSnapshot target, Plan expected,
                             Ownership owners) {
        SchemaEvolution.apply(database, current, target, expected, owners);
    }
}
