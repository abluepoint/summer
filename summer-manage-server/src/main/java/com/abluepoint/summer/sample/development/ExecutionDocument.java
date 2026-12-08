package com.abluepoint.summer.sample.development;

import java.io.Closeable;
import java.io.DataInputStream;
import java.util.ArrayList;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributeView;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.Link;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriUtils;

record ExecutionDocument(String name, long size, InputStream content) implements Closeable {
    private static final Parser MARKDOWN = Parser.builder().includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES).build();
    private static final Pattern SCHEME = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*:");
    private static final Pattern LINE = Pattern.compile(":\\d+(?::\\d+)?$");

    static ExecutionDocument open(String message, int offset, Path workspace, List<Path> roots) throws IOException {
        if (message == null || offset < 0 || offset >= message.length()) throw missing();
        class Destination extends AbstractVisitor {
            String value;
            @Override public void visit(Link link) {
                var spans = link.getSourceSpans();
                if (!spans.isEmpty() && spans.getFirst().getInputIndex() == offset) value = link.getDestination();
            }
        }
        var link = new Destination();
        MARKDOWN.parse(message).accept(link);
        if (link.value == null) throw missing();
        Path file = resolve(workspace, link.value);
        Path root = roots.stream().filter(file::startsWith).max(java.util.Comparator.comparingInt(Path::getNameCount))
                .orElseThrow(ExecutionDocument::refused);
        if (file.equals(root)) throw refused();
        for (Path part : root.relativize(file)) if (part.toString().startsWith(".")) throw refused();
        // Anchor each lookup to its open parent, including the configured root's ancestors.
        try (var top = Files.newDirectoryStream(file.getRoot())) {
            if (!(top instanceof SecureDirectoryStream<Path> directory))
                return openWithWorker(root, root.relativize(file));
            return openAt(directory, file, 0);
        } catch (NoSuchFileException | NotDirectoryException absent) {
            throw missing();
        } catch (FileSystemException inaccessible) {
            throw refused();
        }
    }

    // The macOS JDK does not expose SecureDirectoryStream. The local runtime worker
    // opens the same path using descriptor-relative, no-follow operations.
    private static ExecutionDocument openWithWorker(Path root, Path relative) throws IOException {
        var args = new ArrayList<>(List.of("python3", "-I", "-u", "-c", LocalRuntimeProjectFiles.workerScript(),
                "--download-document", root.toString()));
        for (Path part : relative) args.add(part.toString());
        Process worker;
        try {
            worker = new ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "运行时文件读取服务不可用");
        }
        var input = new DataInputStream(worker.getInputStream());
        try {
            worker.getOutputStream().close();
            int status = input.read();
            if (status == 'N') throw missing();
            if (status != 'O') throw refused();
            return new ExecutionDocument(relative.getFileName().toString(), input.readLong(), input);
        } catch (IOException | RuntimeException failed) {
            input.close();
            worker.destroyForcibly();
            throw failed;
        }
    }

    private static Path resolve(Path workspace, String destination) {
        String path = LINE.matcher(destination.split("[?#]", 2)[0]).replaceFirst("");
        if (path.regionMatches(true, 0, "file://localhost/", 0, 17)) path = path.substring(16);
        else if (path.regionMatches(true, 0, "file:///", 0, 8)) path = path.substring(7);
        else if (path.regionMatches(true, 0, "file:/", 0, 6) && !path.startsWith("file://")) path = path.substring(5);
        else if (SCHEME.matcher(path).find() && !path.matches("^[A-Za-z]:[/\\\\].*")) throw refused();
        try {
            path = LINE.matcher(UriUtils.decode(path, StandardCharsets.UTF_8)).replaceFirst("");
            if (path.isBlank() || path.startsWith("//") || path.startsWith("\\\\")
                    || path.codePoints().anyMatch(Character::isISOControl)) throw refused();
            return workspace.resolve(Path.of(path)).normalize();
        } catch (IllegalArgumentException invalid) {
            throw refused();
        }
    }

    private static ExecutionDocument openAt(SecureDirectoryStream<Path> directory, Path path, int index) throws IOException {
        var name = path.getName(index);
        if (index + 1 < path.getNameCount()) {
            try (var child = directory.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS)) {
                return openAt(child, path, index + 1);
            }
        }
        var attrs = directory.getFileAttributeView(name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.readAttributes().isRegularFile()) throw refused();
        var channel = directory.newByteChannel(name, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
        return new ExecutionDocument(name.toString(), channel.size(), Channels.newInputStream(channel));
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "文档不存在，或原消息中的链接已变更");
    }

    private static ResponseStatusException refused() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "此会话无法读取该文档");
    }

    @Override public void close() throws IOException { content.close(); }
}
