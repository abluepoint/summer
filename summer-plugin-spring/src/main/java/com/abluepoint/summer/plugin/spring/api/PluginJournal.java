package com.abluepoint.summer.plugin.spring.api;

import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.spring.internal.data.BusinessJournal;
import java.time.Instant;
import java.util.function.Consumer;

/** Host-only delivery. Audit metadata does not contain request bodies, responses or authorization headers. */
public final class PluginJournal {
    private PluginJournal() {}

    public record Summary(long committed, long pending) {}
    public record Event(String eventId, String pluginId, String installation, String version, long revision,
                        String operation, String tenant, String actor, String requestId, String outcome, Instant time) {}

    public static Summary inspect(PluginDatabase database, PluginSnapshot descriptor, String installation) {
        return BusinessJournal.open(database, descriptor).summary(installation);
    }

    public static void deliver(PluginDatabase database, PluginSnapshot descriptor, String installation,
                               Consumer<Event> receiver) {
        BusinessJournal.open(database, descriptor).deliver(installation, receiver);
    }
}
