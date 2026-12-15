package com.abluepoint.summer.sample.development;

import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;

/** Runtime choices available to the account starting or resuming an execution. */
public interface ExecutionRuntimeDirectory {
    record Option(UUID id, String name, String workspace, int maxConcurrency, String repositoryId, String repositoryDirectory) {
        public Option(UUID id, String name, String workspace, int maxConcurrency) {
            this(id, name, workspace, maxConcurrency, null, null);
        }
    }

    List<Path> roots();
    boolean configured();
    Set<UUID> authorized(String enterprise, String subject);
    OptionalInt maxConcurrency(String enterprise, String subject, UUID id);
    List<Option> choices(String enterprise, String subject);
}
