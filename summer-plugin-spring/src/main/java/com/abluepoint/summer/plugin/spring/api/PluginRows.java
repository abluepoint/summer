package com.abluepoint.summer.plugin.spring.api;

import com.abluepoint.summer.plugin.api.PluginInvocation.Records;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.spring.internal.data.TrackedRows;
import java.util.Map;

/** Host-only reads of one authorized record. Neither connection nor stamp is exported to the bundle. */
public interface PluginRows {
    record Stamp(String instance, long change, long version) {
        public Stamp {
            if (instance == null || instance.length() != 36 || change < 1 || version < 1)
                throw new IllegalArgumentException("Invalid plugin record stamp");
            java.util.UUID.fromString(instance);
        }
    }

    static PluginRows open(PluginDatabase database, PluginSnapshot snapshot, String operation, String detail) {
        return new TrackedRows(database, snapshot, operation, detail);
    }

    Stamp stamp(String tenant, String id, Records range);
    Map<String,Object> projection(String tenant, String id, Records range, Stamp expected);
}
