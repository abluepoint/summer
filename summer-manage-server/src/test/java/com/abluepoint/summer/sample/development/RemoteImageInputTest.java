package com.abluepoint.summer.sample.development;

import static com.abluepoint.summer.sample.development.AgentRuntime.*;
import static org.assertj.core.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class RemoteImageInputTest {
    private final Path workspace = Path.of("/remote/work");
    private final RemoteCodexChannel link = new RemoteCodexChannel(UUID.randomUUID().toString(),
            "tenant", "alice", workspace.toString(), List.of(), List.of());
    private final CodexAppServerRuntime runtime = new CodexAppServerRuntime(workspace, List.of(),
            CodexAppServerRuntime.Sandbox.READ_ONLY, link);
    private final UUID client = UUID.randomUUID();
    private final UUID runId = UUID.randomUUID();
    private final JsonMapper json = JsonMapper.builder().build();
    private RemoteCodexChannel.Subscription subscription;
    private RemoteCodexChannel.Command command;
    private long sequence;
    @TempDir Path staging;

    @Test void uploadsInOrderAndStartsOnceWithoutSendingServerPaths() throws Exception {
        var picture = new byte[2 * 1024 * 1024 + 37];
        new java.util.Random(42).nextBytes(picture);
        var images = List.of(Files.write(staging.resolve("one"), picture), Files.writeString(staging.resolve("two"), "second"));
        var result = open(images);
        for (int index = 0; index < images.size(); index++) {
            var received = new ByteArrayOutputStream();
            while (received.size() < Files.size(images.get(index))) {
                var part = next("summer/image/upload");
                assertThat(part.path("threadId").asString()).isEqualTo("thread");
                assertThat(part.path("index").asInt()).isEqualTo(index);
                assertThat(part.path("offset").asLong()).isEqualTo(received.size());
                assertThat(part.path("size").asLong()).isEqualTo(Files.size(images.get(index)));
                assertThat(part.path("chunk").asString()).hasSizeLessThanOrEqualTo(1024 * 1024);
                received.write(Base64.getDecoder().decode(part.path("chunk").asString()));
                reply(Map.of("index", index, "offset", received.size()));
            }
            assertThat(received.toByteArray()).isEqualTo(Files.readAllBytes(images.get(index)));
        }
        var turn = next("turn/start");
        assertThat(turn.path("summerImageCount").asInt()).isEqualTo(2);
        assertThat(turn.path("input").size()).isEqualTo(1);
        assertThat(turn.path("input").path(0).path("text").asString()).isEqualTo("看图");
        assertThat(turn.path("sandboxPolicy").path("type").asString()).isEqualTo("readOnly");
        reply(Map.of("turn", Map.of("id", "turn")));
        send(Map.of("method", "turn/completed", "params", Map.of("threadId", "thread",
                "turn", Map.of("id", "turn", "status", "completed"))));
        assertThat(result.get(5, TimeUnit.SECONDS).status()).isEqualTo(RunStatus.SUCCEEDED);
        expectClose();
    }

    @Test void resumesDesktopChatWithOnlyTheSelectedWorkspaceBeforeUploading() throws Exception {
        var result = resumeWithImage(false);
        var upload = next("summer/image/upload");
        reply(Map.of("index", 0, "offset", upload.path("size").asLong()));
        var turn = next("turn/start");
        assertThat(turn.path("runtimeWorkspaceRoots")).isEqualTo(json.valueToTree(List.of(workspace.toString())));
        assertThat(turn.path("sandboxPolicy").path("writableRoots")).isEqualTo(turn.path("runtimeWorkspaceRoots"));
        assertThat(turn.path("summerImageCount").asInt()).isOne();
        reply(Map.of("turn", Map.of("id", "turn")));
        send(Map.of("method", "turn/completed", "params", Map.of("threadId", "thread",
                "turn", Map.of("id", "turn", "status", "completed"))));
        assertThat(result.get(5, TimeUnit.SECONDS).status()).isEqualTo(RunStatus.SUCCEEDED);
        expectClose();
    }

    @Test void stillRefusesExtraWritableRootsBeforeUploading() throws Exception {
        var result = resumeWithImage(true).get(5, TimeUnit.SECONDS);
        assertThat(result.status()).isEqualTo(RunStatus.FAILED);
        assertThat(result.failure().orElseThrow().message()).contains("权限", "未执行");
        expectClose();
    }

    private CompletableFuture<RunResult> resumeWithImage(boolean ignoreRoots) throws Exception {
        var scoped = new CodexAppServerRuntime(workspace, List.of(), CodexAppServerRuntime.Sandbox.WORKSPACE_WRITE, link);
        var session = new SessionRef(Provider.CODEX_APP_SERVER, "thread");
        var image = Files.writeString(staging.resolve("one"), "image");
        var result = initialize(scoped, new RunRequest(runId, workspace, "web", "看图", Optional.of(session),
                Duration.ofSeconds(30), null, null, List.of(image)));
        var thread = Map.of("id", "thread", "cwd", workspace.toString());
        next("thread/read");
        reply(Map.of("thread", thread));
        var resume = next("thread/resume");
        assertThat(resume.path("runtimeWorkspaceRoots")).isEqualTo(json.valueToTree(List.of(workspace.toString())));
        reply(Map.of("thread", thread, "approvalPolicy", "on-request", "approvalsReviewer", "user",
                "sandbox", Map.of("type", "workspaceWrite", "networkAccess", false,
                        "excludeTmpdirEnvVar", true, "excludeSlashTmp", true,
                        "writableRoots", ignoreRoots ? List.of("/remote/.codex/visualizations/thread") : List.of())));
        return result;
    }

    @Test void aRejectedUploadNeverFallsBackToText() throws Exception {
        var result = open(List.of(Files.writeString(staging.resolve("one"), "image")));
        next("summer/image/upload");
        send(Map.of("id", command.packet().frame().get("id"), "error", Map.of("code", -32000)));
        assertThat(result.get(5, TimeUnit.SECONDS).failure().orElseThrow().code()).isEqualTo(FailureCode.IMAGE_UPLOAD_FAILED);
        expectClose();
    }

    @Test void wrongOffsetCannotStartATurn() throws Exception {
        var result = open(List.of(Files.writeString(staging.resolve("one"), "image")));
        next("summer/image/upload");
        reply(Map.of("index", 0, "offset", 0));
        assertThat(result.get(5, TimeUnit.SECONDS).status()).isEqualTo(RunStatus.FAILED);
        expectClose();
    }

    @Test void stopDuringTransferClosesTheChannelBeforeSubmission() throws Exception {
        var result = open(List.of(Files.writeString(staging.resolve("one"), "image")));
        next("summer/image/upload");
        assertThat(runtime.interrupt(runId).toCompletableFuture().get(5, TimeUnit.SECONDS)).isEqualTo(ControlReceipt.ACCEPTED);
        assertThat(result.get(5, TimeUnit.SECONDS).status()).isEqualTo(RunStatus.INTERRUPTED);
        expectClose();
    }

    @Test void rejectsMixedAttachmentsBeforeBindingARemoteChat() throws Exception {
        var sessions = new AgentExecutionSessions("tenant", workspace, runtime, false);
        var attachments = TurnAttachments.receive(List.of(
                new MockMultipartFile("files", "photo", null, new byte[]{-1, -40, -1, 0}),
                new MockMultipartFile("files", "fake.png", "image/png", new byte[]{65})));
        try {
            assertThatThrownBy(() -> sessions.submit(link.owner(), runId, runId, "看图", null, null,
                    PermissionPolicy.ASK, attachments)).isInstanceOf(ResponseStatusException.class).hasMessageContaining("图片");
            assertThat(attachments.retained).isFalse();
        } finally {
            attachments.remove();
        }
    }

    private CompletableFuture<RunResult> initialize(CodexAppServerRuntime executor, RunRequest request) throws Exception {
        subscription = link.subscribe(client, null);
        var result = executor.execute(request, event -> {}).toCompletableFuture();
        command = link.next(subscription, 0);
        assertThat(command.packet().kind()).isEqualTo("open");
        next("initialize");
        reply(Map.of());
        next("initialized");
        return result;
    }

    private CompletableFuture<RunResult> open(List<Path> images) throws Exception {
        var result = initialize(runtime, new RunRequest(runId, workspace, "web", "看图", Optional.empty(),
                Duration.ofSeconds(30), null, null, images));
        next("thread/start");
        reply(Map.of("thread", Map.of("id", "thread", "cwd", workspace.toString()),
                "sandbox", Map.of("type", "readOnly", "networkAccess", false),
                "approvalPolicy", "on-request", "approvalsReviewer", "user"));
        return result;
    }

    private JsonNode next(String method) throws Exception {
        command = link.next(subscription, command.sequence());
        var frame = command.packet().frame();
        assertThat(frame.path("method").asString()).isEqualTo(method);
        assertThat(frame.toString()).doesNotContain(staging.toString(), "localImage");
        return frame.path("params");
    }

    private void reply(Map<String, ?> result) throws Exception {
        send(Map.of("id", command.packet().frame().get("id"), "result", result));
    }

    private void send(Map<String, ?> frame) throws Exception {
        var packet = new RemoteCodexChannel.Packet(command.packet().channel(), "frame", json.valueToTree(frame));
        link.receive(new RemoteCodexChannel.Batch(client, subscription.session(), command.sequence(), ++sequence, List.of(packet)));
    }

    private void expectClose() throws Exception {
        assertThat(link.next(subscription, command.sequence()).packet().kind()).isEqualTo("close");
    }
}
