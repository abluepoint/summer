package com.abluepoint.summer.sample.development;

import com.abluepoint.summer.common.error.RecoveryAction;
import com.abluepoint.summer.sample.storage.FileIoError;
import com.abluepoint.summer.common.error.ErrorCategory;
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

    /** A hint for the local agent. It resolves the ID itself and checks the selected root. */
    record CodexSource(UUID id, String directorySha256, boolean writable) {
        static CodexSource forDirectory(UUID id, String root, boolean writable) {
            try {
                var hash = java.security.MessageDigest.getInstance("SHA-256");
                var bytes = root.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                return new CodexSource(id, java.util.HexFormat.of().formatHex(hash.digest(bytes)), writable);
            } catch (java.security.NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }

    /** Resolved by the server from the owned project, never a browser-supplied path. */
    record Workspace(String directory, boolean writable, UUID sourceId) {}

    record ProjectRef(String tenantId, UUID runtimeId, UUID projectId, CodexSource codex, Workspace workspace) {
        public ProjectRef(String tenantId, UUID runtimeId, UUID projectId, CodexSource codex) {
            this(tenantId, runtimeId, projectId, codex, null);
        }

        public ProjectRef(String tenantId, UUID runtimeId, UUID projectId) {
            this(tenantId, runtimeId, projectId, null);
        }
    }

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

    enum ReturnCode implements FileIoError {
        INVALID_REQUEST(13101, ErrorCategory.INVALID_ARGUMENT),
        NOT_FOUND(33102, ErrorCategory.NOT_FOUND),
        REFUSED(23103, ErrorCategory.FORBIDDEN),
        CONFLICT(33104, ErrorCategory.CONFLICT),
        IO_ERROR(43105, ErrorCategory.INTERNAL_ERROR),
        RUNTIME_UNAVAILABLE(43106, ErrorCategory.INTERNAL_ERROR);

        private final int code;
        private final ErrorCategory category;

        ReturnCode(int code, ErrorCategory category) {
            this.code = code;
            this.category = category;
        }

        @Override public ErrorCategory category() { return category; }
        @Override public int code() { return code; }
        @Override public RecoveryAction recoveryAction() {
            return this == RUNTIME_UNAVAILABLE ? RecoveryAction.RETRY_LATER : FileIoError.super.recoveryAction();
        }
        public String messageKey() { return "PROJECT_FILE_" + name(); }
        @Override public String defaultMessage() { return name(); }

        public static ReturnCode from(IOException error) {
            return FileIoError.reason(error) instanceof ReturnCode reason ? reason : IO_ERROR;
        }
    }
}
