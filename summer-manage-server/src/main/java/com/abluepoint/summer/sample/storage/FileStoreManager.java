package com.abluepoint.summer.sample.storage;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.time.Instant;

/** Repository IDs address registered locations. Callers own input and returned streams. */
public interface FileStoreManager {
    enum Type { LOCAL, S3 }

    /** Private transient files for consumers requiring OS paths. Never enlist these in the shared catalog. */
    final class Staging implements AutoCloseable {
        private final Path directory;

        public Staging() throws IOException {
            directory = Files.createTempDirectory("summer-agent-files-");
        }

        public Path upload(String name, InputStream input, long size) throws IOException {
            Path file = directory.resolve(DefaultFileStoreManager.childKey("", name));
            LocalFileStorage.store(file, input, size, false);
            return file;
        }

        @Override public void close() throws IOException {
            try (var paths = Files.newDirectoryStream(directory)) {
                for (var path : paths) Files.deleteIfExists(path);
            }
            Files.deleteIfExists(directory);
        }
    }

    record Repository(String id, String name, Type type, String path) {}
    record Summary(String id, String name, Type type, String path, String state,
                          Long blobCount, Long totalSize, Long availableSpace) {}

    record Entry(String name, boolean folder, long size, String createdBy, Instant createdAt) {
        public Entry(String name, boolean folder, long size) {
            this(name, folder, size, null, null);
        }

        @JsonProperty("identityDocument")
        @JsonInclude(JsonInclude.Include.NON_DEFAULT)
        public boolean identityDocument() {
            return !folder && DefaultFileStoreManager.isIdentityDocument(name);
        }
    }
    record Choice(String id, String name) {}

    List<Choice> choices();
    Repository describeRepository(String id);
    List<Entry> entries(String id, String folder) throws IOException;
    List<Entry> entries(String id, String folder, Supplier<Map<String, Instant>> identityDocumentTimes) throws IOException;
    void createFolder(String id, String folder, String name) throws IOException;
    void upload(String id, String folder, String name, InputStream input, long size) throws IOException;

    Repository register(String name, Type type, String path) throws IOException;

    Repository register(String name, Type type, String path, String accessKeyId, String secretAccessKey) throws IOException;

    /** Creating a new S3 bucket requires explicit credentials and never adopts an existing bucket. */
    Repository register(String name, Type type, String path, String accessKeyId, String secretAccessKey,
                        boolean createBucket) throws IOException;

    void updateCredentials(String id, String accessKeyId, String secretAccessKey) throws IOException;

    /** Removes the registration only. Existing objects survive re-registration. */
    void unregister(String id);

    List<Summary> list();

    void write(String id, String key, InputStream input, long size) throws IOException;

    InputStream read(String id, String key) throws IOException;

    byte[] readRange(String id, String key, long offset, int length) throws IOException;

    void deleteEmptyFolder(String id, String key) throws IOException;

    void delete(String id, String key) throws IOException;
}
