package com.abluepoint.summer.sample.development;

import com.abluepoint.summer.sample.storage.FileStoreManager.Staging;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.http.HttpStatus;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/** Files selected for one turn. Only server-created paths are passed to Codex. */
final class TurnAttachments {
    record Preview(String name, String thumbnail, String fileId, boolean image) {
        Preview(String name, String thumbnail) { this(name, thumbnail, null, false); }
    }
    static final TurnAttachments EMPTY = new TurnAttachments(null);
    private static final long LIMIT = 16L * 1024 * 1024;
    record File(String name, Path path, boolean image, String digest) {}
    final List<File> files = new ArrayList<>();
    final List<Preview> previews = new ArrayList<>();
    private final Staging staging;
    boolean retained;

    private TurnAttachments(Staging staging) { this.staging = staging; }

    static TurnAttachments receive(List<MultipartFile> parts) throws IOException {
        if (parts == null || parts.isEmpty() || parts.size() > 8)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择 1 至 8 个附件");
        long bytes = 0;
        for (var part : parts) {
            bytes += part.getSize();
            if (part.getSize() > LIMIT || bytes > 2 * LIMIT)
                throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "单个附件限 16 MiB，合计限 32 MiB");
            String name = part.getOriginalFilename();
            if (name == null || name.isBlank() || name.length() > 180 || name.contains("/") || name.contains("\\")
                    || name.equals(".") || name.equals("..") || name.codePoints().anyMatch(Character::isISOControl))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "附件名称无效");
        }
        var batch = new TurnAttachments(new Staging());
        try {
            for (var part : parts) batch.save(part);
            return batch;
        } catch (IOException | RuntimeException e) {
            batch.remove();
            throw e;
        }
    }

    private void save(MultipartFile part) throws IOException {
        String name = part.getOriginalFilename();
        int dot = name.lastIndexOf('.');
        String suffix = dot >= 0 && name.substring(dot).matches("\\.[A-Za-z0-9]{1,12}") ? name.substring(dot) : "";
        var digest = DigestUtils.getSha256Digest();
        Path path;
        byte[] header;
        try (var input = new java.io.BufferedInputStream(part.getInputStream())) {
            input.mark(12);
            header = input.readNBytes(12);
            input.reset();
            path = staging.upload("attachment-" + files.size() + suffix, new DigestInputStream(input, digest), part.getSize());
        }
        boolean image = imageFormat(header) != null;
        String hash = HexFormat.of().formatHex(digest.digest());
        previews.add(new Preview(name, image ? thumbnail(path) : null,
                "upload-" + DigestUtils.sha256Hex(files.size() + ":" + hash), image));
        files.add(new File(name, path, image, hash));
    }

    void download(String id, TurnOutput.Destination destination) {
        for (int i = 0; i < previews.size(); i++) {
            if (!id.equals(previews.get(i).fileId())) continue;
            var file = files.get(i);
            if (!Files.isRegularFile(file.path(), LinkOption.NOFOLLOW_LINKS)) throw TurnOutput.attachmentMissing();
            // Staging is writable by local execution. Check the original upload before committing a response.
            byte[] content;
            try (var in = Files.newInputStream(file.path(), LinkOption.NOFOLLOW_LINKS)) {
                content = in.readNBytes((int) LIMIT + 1);
            } catch (IOException missing) {
                throw TurnOutput.attachmentMissing();
            }
            if (content.length > LIMIT || !file.digest().equals(DigestUtils.sha256Hex(content)))
                throw TurnOutput.attachmentMissing();
            try {
                destination.open(file.name(), content.length).write(content);
                return;
            } catch (IOException failure) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "文件传输中断，请重试", failure);
            }
        }
        throw TurnOutput.attachmentMissing();
    }

    static String imageFormat(byte[] bytes) {
        String hex = HexFormat.of().formatHex(bytes, 0, Math.min(12, bytes.length));
        if (hex.startsWith("89504e470d0a1a0a")) return "png";
        if (hex.startsWith("ffd8ff")) return "jpeg";
        if (hex.startsWith("474946383761") || hex.startsWith("474946383961")) return "gif";
        if (hex.startsWith("52494646") && hex.endsWith("57454250")) return "webp";
        return null;
    }

    private static String thumbnail(Path path) {
        try (var input = javax.imageio.ImageIO.createImageInputStream(path.toFile())) {
            var readers = javax.imageio.ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return null;
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int size = Math.max(reader.getWidth(0), reader.getHeight(0));
                if (size <= 0 || size > 32768) return null;
                int step = Math.max(1, (size + 143) / 144);
                var params = reader.getDefaultReadParam();
                params.setSourceSubsampling(step, step, 0, 0);
                var bytes = new java.io.ByteArrayOutputStream();
                javax.imageio.ImageIO.write(reader.read(0, params), "png", bytes);
                return "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(bytes.toByteArray());
            } finally { reader.dispose(); }
        } catch (IOException | RuntimeException unsupported) {
            return null;
        }
    }

    boolean sameContent(TurnAttachments other) {
        if (files.size() != other.files.size()) return false;
        for (int i = 0; i < files.size(); i++) {
            var a = files.get(i);
            var b = other.files.get(i);
            if (!a.name().equals(b.name()) || !a.digest().equals(b.digest())) return false;
        }
        return true;
    }

    void remove() {
        if (staging == null) return;
        try {
            staging.close();
        } catch (IOException problem) {
            System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING, "无法清理执行附件目录", problem);
        }
    }
}
