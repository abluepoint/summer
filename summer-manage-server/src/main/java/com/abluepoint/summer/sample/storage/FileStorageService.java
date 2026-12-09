package com.abluepoint.summer.sample.storage;

import com.abluepoint.summer.common.error.ErrorCategory;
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

    enum ErrorCode implements FileIoError {
        INVALID_REQUEST(ErrorCategory.INVALID_ARGUMENT),
        NOT_FOUND(ErrorCategory.NOT_FOUND),
        REFUSED(ErrorCategory.FORBIDDEN),
        CONFLICT(ErrorCategory.CONFLICT),
        IO_ERROR(ErrorCategory.INTERNAL_ERROR);

        private final ErrorCategory category;

        ErrorCode(ErrorCategory category) { this.category = category; }

        @Override public ErrorCategory category() { return category; }
        @Override public String code() { return "FILE_STORAGE_" + name(); }
        @Override public String defaultMessage() { return name(); }

        public static ErrorCode from(IOException error) {
            return FileIoError.reason(error) instanceof ErrorCode reason ? reason : IO_ERROR;
        }
    }
}
