package com.abluepoint.summer.sample.storage;

import static org.assertj.core.api.Assertions.*;

import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

class OperatorFilesTest {
    @Test void verifiesProtectedInputsAndNeverOverwritesAnotherReport(@TempDir Path root) throws Exception {
        var input = Files.writeString(root.resolve("input"), "abc");
        var files = new OperatorFiles(new MockEnvironment()
                .withProperty("test.approval-file", input.toString())
                .withProperty("test.approval-sha256", "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
                .withProperty("test.report-file", root.resolve("report").toString()), "test.");
        Files.setPosixFilePermissions(input, PosixFilePermissions.fromString("rw-------"));
        assertThat(files.approval(3).hash()).isEqualTo(OperatorFiles.sha256(input));
        assertThatThrownBy(() -> files.approval(2)).isInstanceOf(IllegalArgumentException.class);
        Files.setPosixFilePermissions(input, PosixFilePermissions.fromString("rw-rw----"));
        assertThatThrownBy(() -> files.approval(3)).isInstanceOf(IllegalArgumentException.class);
        Files.move(input, root.resolve("other"));
        Files.createSymbolicLink(input, root.resolve("other"));
        assertThatThrownBy(() -> files.approval(3)).isInstanceOf(IllegalArgumentException.class);
        Path output = files.newReport();
        Files.writeString(output, "previous");
        assertThatThrownBy(() -> OperatorFiles.writeReport(output, "next")).isInstanceOf(FileAlreadyExistsException.class);
        assertThat(Files.readString(output)).isEqualTo("previous");
    }
}
