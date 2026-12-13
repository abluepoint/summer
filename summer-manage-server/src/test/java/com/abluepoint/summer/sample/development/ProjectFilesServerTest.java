package com.abluepoint.summer.sample.development;

import java.io.IOException;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import static com.abluepoint.summer.sample.development.ProjectFiles.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@EnabledOnOs({OS.MAC, OS.LINUX})
@Timeout(30)
class ProjectFilesServerTest {
    @TempDir Path temp;

    @Test
    void applicationKeepsTheCapabilityOptIn() {
        new ApplicationContextRunner().withUserConfiguration(LocalProjectFilesConfiguration.class)
                .run(context -> assertThat(context).doesNotHaveBean(ProjectFiles.class));
    }

    @Test
    void createsReopensListsAndReadsThroughTheServerBean() throws Exception {
        Path root = Files.createDirectory(temp.toRealPath().resolve("project"));
        Files.createDirectory(root.resolve("src"));
        ProjectRef ref = ref();
        Authentication writer = actor("project-writer");
        Authentication reader = actor("project-reader");
        byte[] text = "Summer 项目\n第二行".getBytes(StandardCharsets.UTF_8);
        configure(ref, root).run(context -> {
            assertThat(context).hasSingleBean(ProjectFiles.class);
            ProjectFiles files = context.getBean(ProjectFiles.class);
            assertThat(files.create(ref, writer, "本机项目")).isEqualTo(new Project(ref, "本机项目"));
            assertThat(files.open(ref, reader)).isEqualTo(new Project(ref, "本机项目"));
            assertThat(files.addFile(ref, writer, List.of("src", "notes.txt"), text).size()).isEqualTo(text.length);
            assertThat(files.list(ref, reader, List.of())).extracting(Entry::name).containsExactly("src");
            assertThat(files.list(ref, reader, List.of("src"))).extracting(Entry::name).containsExactly("notes.txt");
            assertThat(files.preview(ref, reader, List.of("src", "notes.txt")).text())
                    .isEqualTo("Summer 项目\n第二行");
            var partial = files.read(ref, reader, List.of("src", "notes.txt"), 1, 4);
            assertThat(partial.content()).containsExactly(Arrays.copyOfRange(text, 1, 5));
            assertThat(partial.more()).isTrue();

            byte[] binary = {0, 1, 2, 3};
            files.addFile(ref, writer, List.of("fixture.bin"), binary);
            assertThat(files.preview(ref, reader, List.of("fixture.bin")).text()).isNull();
            assertThat(files.read(ref, reader, List.of("fixture.bin"), 2, 8).content()).containsExactly((byte) 2, (byte) 3);
            assertThat(Files.readAllBytes(root.resolve("src/notes.txt"))).isEqualTo(text);
        });
        configure(ref, root).run(restarted ->
                assertThat(restarted.getBean(ProjectFiles.class).open(ref, reader).name()).isEqualTo("本机项目"));
    }

    @Test
    void projectAndRuntimeGrantsCoverAllOperationsAndRejectSymlinks() throws Exception {
        Path isolated = temp.toRealPath();
        Path root = Files.createDirectory(isolated.resolve("project"));
        Path outside = Files.createDirectory(isolated.resolve("outside"));
        Path outsideFile = Files.writeString(outside.resolve("outside.txt"), "outside");
        Files.createSymbolicLink(root.resolve("linked-folder"), outside);
        Files.createSymbolicLink(root.resolve("linked.txt"), outsideFile);
        ProjectRef ref = ref();
        Authentication writer = actor("project-writer");
        Authentication reader = actor("project-reader");
        configure(ref, root).run(context -> {
            ProjectFiles files = context.getBean(ProjectFiles.class);
            assertThatThrownBy(() -> files.create(ref, reader, "Denied")).isInstanceOf(AccessDeniedException.class);
            files.create(ref, writer, "Allowed");
            assertThatThrownBy(() -> files.addFile(ref, reader, List.of("new.txt"), new byte[1]))
                    .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> files.open(ref, actor("not-a-member"))).isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> files.open(new ProjectRef("another-tenant", ref.runtimeId(), ref.projectId()), writer))
                    .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> files.open(new ProjectRef(ref.enterpriseId(), ref.runtimeId(), UUID.randomUUID()), writer))
                    .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> files.open(new ProjectRef(ref.enterpriseId(), UUID.randomUUID(), ref.projectId()), writer))
                    .isInstanceOfSatisfying(IOException.class, failure -> assertThat(ReturnCode.from(failure))
                            .isEqualTo(ReturnCode.RUNTIME_UNAVAILABLE));
            assertThat(files.list(ref, reader, List.of())).isEmpty();
            for (List<String> escaped : List.of(List.of(".."), List.of(outside.toString()), List.of("linked-folder"))) {
                assertThatThrownBy(() -> files.list(ref, reader, escaped)).isInstanceOf(IOException.class);
            }
            assertThatThrownBy(() -> files.read(ref, reader, List.of("linked.txt"), 0, 4))
                    .isInstanceOfSatisfying(IOException.class, failure -> assertThat(ReturnCode.from(failure)).isEqualTo(ReturnCode.REFUSED));
            assertThatThrownBy(() -> files.addFile(ref, writer, List.of("linked.txt"), new byte[1]))
                    .isInstanceOfSatisfying(IOException.class, failure -> assertThat(ReturnCode.from(failure)).isEqualTo(ReturnCode.CONFLICT));
            assertThat(Files.readString(outsideFile)).isEqualTo("outside");
            assertThat(root.resolve("new.txt")).doesNotExist();

            Path manifest = root.resolve(".summer-project.json");
            Files.writeString(manifest, Files.readString(manifest).replace(ref.enterpriseId(), "forged-tenant"));
            assertThatThrownBy(() -> files.list(ref, reader, List.of()))
                    .isInstanceOfSatisfying(IOException.class, failure -> assertThat(ReturnCode.from(failure)).isEqualTo(ReturnCode.REFUSED));
        });
    }

    @Test
    void addsWithAtomicConflictWhenTwoCallersUseTheSameName() throws Exception {
        Path root = Files.createDirectory(temp.toRealPath().resolve("project"));
        ProjectRef ref = ref();
        Authentication writer = actor("project-writer");
        configure(ref, root).run(context -> {
            ProjectFiles files = context.getBean(ProjectFiles.class);
            files.create(ref, writer, "Project");
            try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
                var results = callers.invokeAll(List.of(
                        () -> add(files, ref, writer, (byte) 1),
                        () -> add(files, ref, writer, (byte) 2)));
                assertThat(List.of(results.get(0).get(), results.get(1).get())).containsExactlyInAnyOrder(true, false);
            }
            assertThat(files.list(ref, writer, List.of())).extracting(Entry::name).containsExactly("same.bin");
            assertThat(Files.size(root.resolve("same.bin"))).isEqualTo(1);
            try (var children = Files.list(root)) {
                assertThat(children.map(path -> path.getFileName().toString()).toList())
                        .containsExactlyInAnyOrder("same.bin", ".summer-project.json");
            }
        });
    }

    private static boolean add(ProjectFiles files, ProjectRef ref, Authentication actor, byte value) throws Exception {
        try {
            files.addFile(ref, actor, List.of("same.bin"), new byte[]{value});
            return true;
        } catch (IOException failure) {
            assertThat(ReturnCode.from(failure)).isEqualTo(ReturnCode.CONFLICT);
            return false;
        }
    }

    private static ApplicationContextRunner configure(ProjectRef ref, Path root) {
        String prefix = "summer.development.local-files.";
        Path executable = Arrays.stream(System.getenv("PATH").split(File.pathSeparator))
                .map(path -> Path.of(path, "python3")).filter(Path::isAbsolute).filter(Files::isExecutable)
                .findFirst().orElse(null);
        assumeTrue(executable != null, "Python 3 is required for the file-host adapter");
        return new ApplicationContextRunner().withUserConfiguration(LocalProjectFilesConfiguration.class)
                .withPropertyValues(prefix + "enabled=true", prefix + "python-executable=" + executable,
                        prefix + "runtime-id=" + ref.runtimeId(),
                        prefix + "grants[0].enterprise-id=" + ref.enterpriseId(),
                        prefix + "grants[0].project-id=" + ref.projectId(), prefix + "grants[0].root=" + root,
                        prefix + "grants[0].readers[0]=project-reader", prefix + "grants[0].writers[0]=project-writer");
    }

    private static ProjectRef ref() {
        return new ProjectRef("enterprise-fixture", UUID.randomUUID(), UUID.randomUUID());
    }

    private static Authentication actor(String principal) {
        return UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of());
    }
}
