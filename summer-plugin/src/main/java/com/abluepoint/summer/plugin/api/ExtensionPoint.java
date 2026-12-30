package com.abluepoint.summer.plugin.api;

import java.util.Map;

/**
 * Host adapter for one major version of an extension. Only the host registers adapters.
 * Validation is also run during package preview and must not start services or write state.
 */
public interface ExtensionPoint<T> {
    record Key(String name, int major) {
        public Key {
            if (name == null || name.length() > 120 || !name.matches("[a-z][a-z0-9-]*(\\.[a-z][a-z0-9-]*)+")
                    || major < 1) throw new IllegalArgumentException("Invalid extension point key");
        }
        @Override public String toString() { return name + "@" + major; }
    }

    /** One immutable JSON entry and the operation IDs and HTTP methods declared by its owner. */
    record Contribution(String pluginId, String domain, String id, String json, Map<String, String> operations) {
        public Contribution { operations = Map.copyOf(operations); }
    }

    /** Close must withdraw the contribution and be safe to retry after a partial failure. */
    @FunctionalInterface
    interface Prepared extends AutoCloseable {
        @Override void close();
    }

    Key key();
    T validate(Contribution item);

    /** Prepare a private handle. Only an active runtime revision may serve requests. */
    Prepared prepare(PluginSnapshot owner, T contribution);
}
