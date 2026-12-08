package com.abluepoint.summer.sample.development;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import org.springframework.security.core.Authentication;

/** Server-side file operations scoped to a project on its registered file runtime. */
public interface ProjectFiles {
    Project create(ProjectRef project, Authentication actor, String name) throws IOException;

    Project open(ProjectRef project, Authentication actor) throws IOException;

    List<Entry> list(ProjectRef project, Authentication actor, List<String> folder) throws IOException;

    Entry addFile(ProjectRef project, Authentication actor, List<String> path, byte[] content) throws IOException;

    Preview preview(ProjectRef project, Authentication actor, List<String> path) throws IOException;

    ReadResult read(ProjectRef project, Authentication actor, List<String> path, long offset, int maxBytes)
            throws IOException;

    record ProjectRef(String enterpriseId, UUID runtimeId, UUID projectId) {}

    record Project(ProjectRef ref, String name) {}

    record Entry(String name, boolean directory, long size, long modifiedAtMillis) {}

    /** Text is null when only file metadata is available. */
    record Preview(Entry entry, String text, boolean truncated) {}

    record ReadResult(Entry entry, long offset, byte[] content, boolean more) {
        public ReadResult {
            content = content.clone();
        }

        @Override
        public byte[] content() {
            return content.clone();
        }
    }

    enum ErrorCode { INVALID_REQUEST, NOT_FOUND, REFUSED, CONFLICT, IO_ERROR, RUNTIME_UNAVAILABLE }

    final class FileFailure extends IOException {
        private final ErrorCode code;

        public FileFailure(ErrorCode code, String message) {
            super(message);
            this.code = code;
        }

        public ErrorCode code() {
            return code;
        }
    }
}
