package com.abluepoint.summer.sample.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.core.env.Environment;

/** Local operator inputs and write-once reports, including commands run before the catalog exists. */
public record OperatorFiles(Environment environment, String prefix) {
    public record Approval(byte[] bytes, String hash) {}

    private Path path(String property) {
        return Path.of(environment.getRequiredProperty(prefix + property));
    }

    public Path newReport() {
        Path output = path("report-file").toAbsolutePath();
        if (Files.exists(output, LinkOption.NOFOLLOW_LINKS))
            throw new IllegalArgumentException("New report path required");
        return output;
    }

    public static String sha256(Path artifact) throws IOException {
        try (var input = Files.newInputStream(artifact, LinkOption.NOFOLLOW_LINKS)) {
            return DigestUtils.sha256Hex(input);
        }
    }

    public static void writeReport(Path output, String json) throws IOException {
        Files.writeString(output, json, StandardOpenOption.CREATE_NEW);
    }

    public Approval approval(int limit) throws IOException {
        byte[] bytes = protectedFile("approval-file", limit);
        String hash = DigestUtils.sha256Hex(bytes);
        if (!hash.equals(environment.getRequiredProperty(prefix + "approval-sha256")))
            throw new IllegalArgumentException("Approved input changed");
        return new Approval(bytes, hash);
    }

    public byte[] protectedFile(String property, int limit) throws IOException {
        Path file = path(property);
        var attrs = Files.readAttributes(file, java.nio.file.attribute.PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isRegularFile() || attrs.size() > limit
                || attrs.permissions().contains(PosixFilePermission.GROUP_WRITE)
                || attrs.permissions().contains(PosixFilePermission.OTHERS_WRITE))
            throw new IllegalArgumentException("Protected bounded input required");
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(limit + 1);
            if (bytes.length > limit) throw new IllegalArgumentException("Input too large");
            return bytes;
        }
    }
}
