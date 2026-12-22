package com.abluepoint.summer.sample.development;

import static com.abluepoint.summer.sample.development.AgentRuntime.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.abluepoint.summer.sample.resource.BusinessResourceAccess;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

class TurnScreenshotTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final CodexQueries rpc = mock(CodexQueries.class);
    private final UUID thread = UUID.randomUUID();
    private final UUID turn = UUID.randomUUID();
    private final String id = "shot-" + DigestUtils.sha256Hex("build/mobile.png");
    private final String png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=";

    @Test
    void browserCanUseTheChatImageNameAndInferTheExtension() {
        var sessions = mock(AgentExecutionSessions.class);
        var access = mock(BusinessResourceAccess.class);
        var actor = mock(Authentication.class);
        when(actor.getName()).thenReturn("alice");
        var tenant = Domain.tenant("tenant");
        when(access.requirePreservingDenial(eq(tenant), eq(actor), anyString(), eq("enterprise.agent-execution.run")))
                .thenReturn(true);
        when(access.requireHttp(eq(tenant), eq(actor), eq("GET"), anyString(), eq("enterprise.agent-execution.run")))
                .thenReturn(true);
        var owner = new AgentExecutionSessions.Owner("tenant", "alice");
        when(sessions.image(owner, thread, turn, id)).thenReturn(new GeneratedImage("png", Base64.getDecoder().decode(png)));
        var controller = new AgentExecutionController(null, new AgentExecutionProfiles(null, sessions, null),
                access, null, null, null);
        var headers = controller.image("tenant", thread, turn, id, actor).getHeaders();
        assertThat(headers.getContentDisposition().isAttachment()).isTrue();
        assertThat(headers.getContentDisposition().getFilename()).isNull();
        assertThat(headers.getContentType()).isEqualTo(MediaType.IMAGE_PNG);
    }

    @Test
    void readsOnlyOutputLinkedByTheCompletedLocalTurn(@TempDir Path folder) throws Exception {
        var root = folder.toRealPath();
        var path = Files.createDirectories(root.resolve("build")).resolve("mobile.png");
        Files.write(path, Base64.getDecoder().decode(png));
        long now = Instant.now().getEpochSecond();
        var row = Map.of("id", turn.toString(), "startedAt", now - 2, "completedAt", now,
                "status", "completed", "items", List.of(Map.of("type", "agentMessage", "phase", "final_answer",
                        "text", "[查看移动端效果](build/mobile.png)")));
        when(rpc.call(eq("thread/turns/list"), anyMap())).thenReturn(json.valueToTree(Map.of("data", List.of(row))));
        var image = GeneratedImage.screenshot(rpc, thread, turn, id, root);
        assertThat(image.format()).isEqualTo("png");
        assertThat(image.bytes()).isEqualTo(Files.readAllBytes(path));
        assertThatThrownBy(() -> GeneratedImage.screenshot(rpc, thread, UUID.randomUUID(), id, root))
                .isInstanceOf(ResponseStatusException.class);
        Files.delete(path);
        assertThatThrownBy(() -> GeneratedImage.screenshot(rpc, thread, turn, id, root))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void checksRemoteTurnAndIdBeforeReadingChunks() throws Exception {
        var chunk = Map.of("imageId", id, "turnId", turn.toString(), "chunk", png.substring(0, 8), "length", png.length());
        when(rpc.call(eq("summer/image/screenshot"), anyMap())).thenReturn(
                json.valueToTree(Map.of("nextCursor", "older")), json.valueToTree(chunk));
        when(rpc.call("summer/image/next", Map.of("offset", 8))).thenReturn(json.valueToTree(Map.of("chunk", png.substring(8))));
        assertThat(GeneratedImage.screenshot(rpc, thread, turn, id, null).bytes()).isEqualTo(Base64.getDecoder().decode(png));
        verify(rpc).call("summer/image/screenshot", Map.of("threadId", thread.toString(),
                "imageId", id, "turnId", turn.toString(), "cursor", "older"));
        assertThatThrownBy(() -> GeneratedImage.screenshot(rpc, thread, UUID.randomUUID(), id, null))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> GeneratedImage.screenshot(rpc, thread, turn, "shot-" + "0".repeat(64), null))
                .isInstanceOf(ResponseStatusException.class);
        verify(rpc, times(1)).call(eq("summer/image/next"), anyMap());
    }

    @Test
    void webSessionsOnlyExposeTheirOwnSuccessfulBoundTurn() {
        var runtime = mock(AgentRuntime.class);
        var history = mock(CodexDesktopHistory.class);
        var owner = new AgentExecutionSessions.Owner("tenant", "alice");
        var sessions = new AgentExecutionSessions("tenant", Path.of("/project"), runtime, false, "", history);
        var chat = UUID.randomUUID();
        var provider = new SessionRef(Provider.CODEX_APP_SERVER, thread.toString());
        when(runtime.execute(any(), any())).thenAnswer(call -> {
            Consumer<RunEvent> sink = call.getArgument(1);
            sink.accept(new RunEvent(1, Instant.now(), new SessionBound(provider)));
            return CompletableFuture.completedFuture(new RunResult(RunStatus.SUCCEEDED,
                    Optional.of("[截图](build/mobile.png)"), Optional.empty(), turn.toString()));
        });
        sessions.submit(owner, chat, chat, "截图", null, null);
        sessions.image(owner, chat, chat, id);
        verify(history).image(thread, null, turn, id);
        assertThatThrownBy(() -> sessions.image(owner, chat, UUID.randomUUID(), id)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> sessions.image(new AgentExecutionSessions.Owner("tenant", "other"), chat, chat, id))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> sessions.image(new AgentExecutionSessions.Owner("other", "alice"), chat, chat, id))
                .isInstanceOf(ResponseStatusException.class);
        var file = "file-" + DigestUtils.sha256Hex("notes.txt");
        TurnOutput.Destination sink = (name, length) -> java.io.OutputStream.nullOutputStream();
        sessions.file(owner, chat, chat, file, sink);
        verify(history).file(thread, null, turn, file, sink);
        for (var other : List.of(new AgentExecutionSessions.Owner("other", "alice"),
                new AgentExecutionSessions.Owner("tenant", "bob")))
            assertThatThrownBy(() -> sessions.file(other, chat, chat, file, sink)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> sessions.file(owner, chat, UUID.randomUUID(), file, sink))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoMoreInteractions(history);
    }
}
