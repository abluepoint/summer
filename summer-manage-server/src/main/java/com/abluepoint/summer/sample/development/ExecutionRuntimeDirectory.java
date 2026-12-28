package com.abluepoint.summer.sample.development;

import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;

/** Runtime choices available to the account starting or resuming an execution. */
public interface ExecutionRuntimeDirectory {
    record Option(UUID id, String name, String workspace, int maxConcurrency, String repositoryId,
                  String repositoryDirectory, AgentRuntime.Provider provider) {
        public Option(UUID id, String name, String workspace, int maxConcurrency, String repositoryId, String repositoryDirectory) {
            this(id, name, workspace, maxConcurrency, repositoryId, repositoryDirectory, AgentRuntime.Provider.CODEX_APP_SERVER);
        }

        @com.fasterxml.jackson.annotation.JsonProperty
        public AgentRuntime.Capabilities capabilities() { return provider.capabilities(); }

        public Option(UUID id, String name, String workspace, int maxConcurrency) {
            this(id, name, workspace, maxConcurrency, null, null);
        }
    }

    /** The caller resolves grants and obtains an online Option before dispatch. */
    default AgentRuntime executor(UUID id, AgentRuntime.Provider provider, AgentRuntime fallback) {
        if (provider != AgentRuntime.Provider.CODEX_APP_SERVER) throw new IllegalArgumentException("Unbound provider");
        return fallback;
    }

    List<Path> roots();
    boolean configured();
    Set<UUID> authorized(String enterprise, String subject);
    OptionalInt maxConcurrency(String enterprise, String subject, UUID id);
    List<Option> choices(String enterprise, String subject);
}
