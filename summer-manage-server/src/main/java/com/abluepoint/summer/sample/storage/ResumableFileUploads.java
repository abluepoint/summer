package com.abluepoint.summer.sample.storage;

import com.abluepoint.summer.common.error.CommonErrorCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.mvc.error.MvcErrorCode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.unit.DataSize;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardOpenOption.*;

@Service
public class ResumableFileUploads {
    public record Progress(long offset, boolean uploaded) {}

    private final FileStoreManager files;
    private final Path staging;
    private final long maxSize;
    private Instant nextSweep = Instant.MIN;

    ResumableFileUploads(FileStoreManager files, @Value("${summer.storage.root:./data/file-repositories}") Path root,
                         @Value("${spring.servlet.multipart.max-file-size:1MB}") DataSize maxSize) {
        this.files = files;
        this.staging = root.toAbsolutePath().normalize().resolve(".upload-sessions");
        this.maxSize = maxSize.toBytes();
    }

    // A private staging file contains a one-byte completion flag followed by the confirmed prefix.
    // The shared-volume lock also serializes retries from different application instances.
    public Progress receive(String actor, String repository, String folder, String name, String uploadId,
                            long size, Long offset, InputStream input, long length) throws IOException {
        var key = DefaultFileStoreManager.childKey(folder, name);
        if (size < 0 || offset != null && (offset < 0 || offset > size || length > size - offset)
                || offset == null && length != 0 || offset != null && length == 0 && offset != size)
            throw SummerException.withMessage(CommonErrorCode.INVALID_ARGUMENT, "分片位置或长度无效");
        if (maxSize >= 0 && size > maxSize)
            throw new SummerException(MvcErrorCode.REQUEST_BODY_TOO_LARGE);
        Files.createDirectories(staging);
        sweepExpired();
        Path path = staging.resolve(sessionKey(actor, repository, key, uploadId, size));
        if (!Files.exists(path)) {
            if (files.entries(repository, folder).stream().anyMatch(entry -> entry.name().equals(name)))
                throw new FileAlreadyExistsException(name);
            if (offset == null) return new Progress(0, false);
        }
        try (var channel = FileChannel.open(path, CREATE, READ, WRITE, LinkOption.NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            if (lock == null) throw busy();
            if (channel.size() == 0) channel.write(ByteBuffer.wrap(new byte[]{0}));
            var flag = ByteBuffer.allocate(1);
            channel.read(flag, 0);
            if (flag.get(0) == 1) return new Progress(size, true);
            long confirmed = channel.size() - 1;
            if (offset == null || offset != confirmed) return new Progress(confirmed, false);
            channel.position(confirmed + 1);
            try {
                if (input.transferTo(Channels.newOutputStream(channel)) != length)
                    throw new IOException("分片长度不匹配");
                channel.force(false);
            } catch (IOException failed) {
                channel.truncate(confirmed + 1);
                throw failed;
            }
            confirmed += length;
            if (confirmed < size) return new Progress(confirmed, false);
            channel.position(1);
            files.upload(repository, folder, name, Channels.newInputStream(channel), size);
            channel.write(ByteBuffer.wrap(new byte[]{1}), 0);
            channel.force(true);
            channel.truncate(1);
            return new Progress(size, true);
        } catch (OverlappingFileLockException collision) {
            throw busy();
        }
    }

    private static SummerException busy() {
        return SummerException.withMessage(CommonErrorCode.CONFLICT, "此上传任务仍在处理中，请稍后继续");
    }

    private static String sessionKey(String actor, String repository, String key, String uploadId, long size) {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            for (String field : new String[]{actor, repository, key, uploadId, Long.toString(size)}) {
                hash.update(field.getBytes(UTF_8));
                hash.update((byte) 0);
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    // Collect abandoned prefixes and completion receipts at most hourly while uploads are in use.
    private synchronized void sweepExpired() throws IOException {
        var now = Instant.now();
        if (now.isBefore(nextSweep)) return;
        var cutoff = FileTime.from(now.minus(Duration.ofDays(7)));
        try (var entries = Files.newDirectoryStream(staging)) {
            for (var path : entries) {
                if (!path.getFileName().toString().matches("[0-9a-f]{64}")) continue;
                try {
                    if (Files.getLastModifiedTime(path).compareTo(cutoff) >= 0) continue;
                    try (var channel = FileChannel.open(path, WRITE, LinkOption.NOFOLLOW_LINKS);
                         var lock = channel.tryLock()) {
                        if (lock != null && Files.getLastModifiedTime(path).compareTo(cutoff) < 0)
                            Files.delete(path);
                    }
                } catch (NoSuchFileException | OverlappingFileLockException ignored) {
                    // Another node collected or is using this session.
                }
            }
        }
        nextSweep = now.plus(Duration.ofHours(1));
    }
}
