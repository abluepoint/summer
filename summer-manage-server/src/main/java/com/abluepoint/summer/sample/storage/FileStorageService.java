package com.abluepoint.summer.sample.storage;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.List;

/** File operations for backend callers using a repository authorized by their application. */
public interface FileStorageService {
    Repository repository(String repositoryId) throws IOException;

    /** Resolves a repository that can be used by multiple application instances. */
    Repository sharedRepository(String repositoryId) throws IOException;

    /** Paths are relative to the registered repository. An empty folder denotes the root. The caller owns all streams. */
    interface Repository {
        List<Entry> list(String folder) throws IOException;

        void createFolder(String folder, String name) throws IOException;

        /** Creates a file and reports a conflict if the name is occupied. */
        void upload(String folder, String name, InputStream input, long size) throws IOException;

        /** Stores content at the key, replacing an existing file when permitted. */
        void write(String key, InputStream input, long size) throws IOException;

        InputStream read(String key) throws IOException;

        /** Reads up to 64 KiB from the requested byte offset. */
        byte[] readRange(String key, long offset, int length) throws IOException;

        void deleteEmptyFolder(String key) throws IOException;

        void delete(String key) throws IOException;
    }

    record Entry(String name, boolean folder, long size, String createdBy, Instant createdAt) {}

    enum ErrorCode { INVALID_REQUEST, NOT_FOUND, CONFLICT, REFUSED, IO_ERROR }

    final class Failure extends IOException {
        private final ErrorCode code;

        public Failure(ErrorCode code, String message) {
            super(message);
            this.code = code;
        }

        public ErrorCode code() {
            return code;
        }
    }
}
