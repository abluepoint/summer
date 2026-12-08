package com.abluepoint.summer.sample.development;

import java.io.IOException;
import java.security.DigestInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/** Files selected for one turn. Only server-created paths are passed to Codex. */
final class TurnAttachments {
    record Preview(String name, String thumbnail) {}
    static final TurnAttachments EMPTY = new TurnAttachments(null);
    private static final long LIMIT = 16L * 1024 * 1024;
    record File(String name, Path path, boolean image, String digest) {}
    final List<File> files = new ArrayList<>();
    final List<Preview> previews = new ArrayList<>();
    private final Path directory;
    boolean retained;

    private TurnAttachments(Path directory) { this.directory = directory; }

    static TurnAttachments receive(List<MultipartFile> parts) throws IOException {
        if (parts == null || parts.isEmpty() || parts.size() > 8)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择 1 至 8 个附件");
        long bytes = 0;
        for (var part : parts) {
            bytes += part.getSize();
            if (part.getSize() > LIMIT || bytes > 2 * LIMIT)
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "单个附件限 16 MiB，合计限 32 MiB");
            String name = part.getOriginalFilename();
            if (name == null || name.isBlank() || name.length() > 180 || name.contains("/") || name.contains("\\")
                    || name.equals(".") || name.equals("..") || name.codePoints().anyMatch(Character::isISOControl))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "附件名称无效");
        }
        var batch = new TurnAttachments(Files.createTempDirectory("summer-agent-files-"));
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
        var path = directory.resolve("attachment-" + files.size() + suffix);
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        try (var input = new DigestInputStream(part.getInputStream(), digest)) {
            Files.copy(input, path);
        }
        byte[] header;
        try (var stream = Files.newInputStream(path)) { header = stream.readNBytes(12); }
        String hex = HexFormat.of().formatHex(header);
        boolean image = hex.startsWith("89504e470d0a1a0a") || hex.startsWith("ffd8ff")
                || hex.startsWith("474946383761") || hex.startsWith("474946383961")
                || hex.startsWith("52494646") && hex.endsWith("57454250");
        previews.add(new Preview(name, image ? thumbnail(path) : null));
        files.add(new File(name, path, image, HexFormat.of().formatHex(digest.digest())));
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
        if (directory == null) return;
        try (var paths = Files.newDirectoryStream(directory)) {
            for (var path : paths) Files.deleteIfExists(path);
            Files.deleteIfExists(directory);
        } catch (IOException problem) {
            System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING, "无法清理执行附件目录", problem);
        }
    }
}
