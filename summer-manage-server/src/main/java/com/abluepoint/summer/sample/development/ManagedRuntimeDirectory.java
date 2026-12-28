package com.abluepoint.summer.sample.development;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

/** Runtime discovery and authenticated subscriptions consumed by the managed transport. */
public interface ManagedRuntimeDirectory {
    record ManagedAppServer(String id, String pairId, long forwardVersion, String workspace, String name,
                                   int maxConcurrency, int port, String key, String repositoryId, String repositoryDirectory,
                                   AgentRuntime.Provider provider) {
        public ManagedAppServer(String id, String pairId, long forwardVersion, String workspace, String name,
                                int maxConcurrency, int port, String key, String repositoryId, String repositoryDirectory) {
            this(id, pairId, forwardVersion, workspace, name, maxConcurrency, port, key, repositoryId, repositoryDirectory,
                    AgentRuntime.Provider.CODEX_APP_SERVER);
        }

        @Override public String toString() { return "ManagedAppServer[id=" + id + "]"; }
    }

    List<ManagedAppServer> managedAppServers(String tenant);

    RemoteCodexChannel.Subscription subscribeRathole(RemoteCodexChannel link, String authorization,
                                                     UUID client, UUID session) throws IOException;
}
