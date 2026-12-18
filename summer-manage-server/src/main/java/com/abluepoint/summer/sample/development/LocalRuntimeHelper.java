package com.abluepoint.summer.sample.development;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.TimeUnit;

/** Start the same file worker for projects, folder selection and published turn outputs. */
final class LocalRuntimeHelper {
    private static Path extracted;

    private LocalRuntimeHelper() {}

    private static synchronized Path executable() throws IOException {
        String override = System.getenv("SUMMER_RUNTIME_HELPER");
        if (override != null && !override.isBlank()) {
            Path file = Path.of(override);
            if (!file.isAbsolute() || !Files.isRegularFile(file) || !Files.isExecutable(file))
                throw new IOException("Invalid SUMMER_RUNTIME_HELPER");
            return file;
        }
        if (extracted != null && Files.isExecutable(extracted)) return extracted;
        String platform = System.getProperty("os.name").startsWith("Mac") ? "macos"
                : "linux-" + switch (System.getProperty("os.arch")) {
                    case "amd64", "x86_64" -> "amd64";
                    case "aarch64", "arm64" -> "arm64";
                    default -> throw new IOException("Unsupported local runtime architecture");
                };
        try (var stream = LocalRuntimeHelper.class.getResourceAsStream("/development/" + platform + "/summer-runtime-helper")) {
            if (stream == null) throw new IOException("Missing local file helper for " + platform);
            var dir = Files.createTempDirectory("summer-runtime-",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            dir.toFile().deleteOnExit();
            var file = dir.resolve("summer-runtime-helper");
            Files.copy(stream, file);
            file.toFile().deleteOnExit();
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("r-x------"));
            extracted = file;
            return file;
        }
    }

    static Process start(String operation) throws IOException {
        var builder = new ProcessBuilder(executable().toString(), operation);
        String home = builder.environment().get("HOME");
        builder.environment().clear();
        if (home != null) builder.environment().put("HOME", home);
        var worker = builder.redirectError(ProcessBuilder.Redirect.DISCARD).start();
        worker.onExit().orTimeout(operation.equals("turn-output") ? 600 : 30, TimeUnit.SECONDS)
                .exceptionally(error -> worker.destroyForcibly());
        return worker;
    }
}
