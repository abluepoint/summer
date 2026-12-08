package com.abluepoint.summer.sample.development;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.time.Instant;
import com.abluepoint.summer.sample.runtimeconnection.LocalExecutionRuntimes;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.*;

class ExecutionDocumentTest {
    @Test
    void opensOnlyActualMarkdownLinksAndPreservesDocumentBytes(@TempDir Path temp) throws Exception {
        var root = temp.toRealPath();
        var target = Files.write(root.resolve("报告 + 1.pdf"), new byte[]{37, 80, 68, 70, 0, -1});
        for (String dest : List.of("<" + target + ">", "报告%20+%201.pdf", target.toUri().toASCIIString() + "#page=1",
                "./报告%20+%201.pdf:12:5")) {
            String message = "成果 🎉\n\n| 说明 |\n| --- |\n| [文档](" + dest + ") |";
            try (var file = ExecutionDocument.open(message, message.indexOf("[文档]"), root, List.of(root))) {
                assertThat(file.name()).isEqualTo(target.getFileName().toString());
                assertThat(file.content().readAllBytes()).isEqualTo(Files.readAllBytes(target));
            }
        }
        String reference = "[成果][doc]\n\n[doc]: <" + target + ">";
        try (var file = ExecutionDocument.open(reference, 0, root, List.of(root))) {
            assertThat(file.content().readAllBytes()).isEqualTo(Files.readAllBytes(target));
        }
        String code = "`[文档](file.txt)`";
        assertThatThrownBy(() -> ExecutionDocument.open(code, 1, root, List.of(root)))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
    }

    @Test
    void desktopDownloadsUseOnlyThatOwnersAuthorizedRuntimeDirectories(@TempDir Path temp) throws Exception {
        var desktopRoot = Files.createDirectory(temp.toRealPath().resolve("desktop"));
        var runtimeRoot = Files.createDirectory(temp.toRealPath().resolve("runtime"));
        var document = Files.writeString(runtimeRoot.resolve("result.txt"), "result");
        var chat = UUID.randomUUID();
        var turn = UUID.randomUUID();
        var owner = new AgentExecutionSessions.Owner("tenant", "alice");
        var history = mock(CodexDesktopHistory.class);
        var bindings = mock(LocalExecutionRuntimes.class);
        var summary = new AgentExecutionSessions.Summary(chat, "文档", Instant.now(), desktopRoot.toString(), null);
        var reply = new AgentExecutionSessions.Turn(turn, "", null, null, "[结果](" + document + ")",
                "", "SUCCEEDED", null, 1, List.of());
        when(history.read(chat)).thenReturn(new AgentExecutionSessions.Detail(summary, List.of(reply)));
        when(bindings.configuredFor("alice")).thenReturn(true);
        when(bindings.choices("tenant", "alice")).thenReturn(List.of(
                new LocalExecutionRuntimes.Option(UUID.randomUUID(), "local", runtimeRoot.toString(), 1)));
        var sessions = new AgentExecutionSessions("tenant", desktopRoot, mock(AgentRuntime.class), false, "alice", history, bindings);
        try (var file = sessions.document(owner, chat, turn, 0)) {
            assertThat(file.content().readAllBytes()).isEqualTo(Files.readAllBytes(document));
        }
        for (var denied : List.of(new AgentExecutionSessions.Owner("tenant", "bob"), new AgentExecutionSessions.Owner("other", "alice")))
            assertThatThrownBy(() -> sessions.document(denied, chat, turn, 0)).isInstanceOf(ResponseStatusException.class);
        when(bindings.choices("tenant", "alice")).thenReturn(List.of());
        assertThatThrownBy(() -> sessions.document(owner, chat, turn, 0))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(403));
    }

    @Test
    void refusesMissingAndInaccessibleDocuments(@TempDir Path temp) throws Exception {
        var root = Files.createDirectory(temp.toRealPath().resolve("project"));
        var elsewhere = Files.writeString(root.resolveSibling("other.txt"), "outside");
        Files.createSymbolicLink(root.resolve("linked.txt"), elsewhere);
        Files.createSymbolicLink(root.resolve("linked-dir"), root.getParent());
        for (String dest : List.of("../other.txt", "linked.txt", "linked-dir/other.txt", ".git/config", "missing.txt",
                "file://remote/share/doc.pdf", "https://example.org/file.pdf")) {
            assertThatThrownBy(() -> ExecutionDocument.open("[doc](" + dest + ")", 0, root, List.of(root)))
                    .isInstanceOf(ResponseStatusException.class);
        }
    }
}
