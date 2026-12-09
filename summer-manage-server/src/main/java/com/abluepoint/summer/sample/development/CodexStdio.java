package com.abluepoint.summer.sample.development;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static com.abluepoint.summer.sample.development.AgentRuntime.ControlReceipt.ACCEPTED;
import static com.abluepoint.summer.sample.development.AgentRuntime.FailureCode.CONNECTION_LOST;
import static com.abluepoint.summer.sample.development.AgentRuntime.FailureCode.PROTOCOL_ERROR;

final class CodexStdio implements CodexConnection {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int MAX_FRAME = 2 * 1024 * 1024;

    private final Process process;
    private final ArrayBlockingQueue<Write> writes = new ArrayBlockingQueue<>(32);
    private final Thread reader;
    private final Thread writer;

    CodexStdio(ProcessBuilder builder, Consumer<JsonNode> receive,
               Consumer<AgentRuntime.FailureCode> fault) throws IOException {
        // Unstructured stderr may contain prompts, paths, or credentials.
        process = builder.redirectError(ProcessBuilder.Redirect.DISCARD).start();
        reader = Thread.startVirtualThread(() -> read(receive, fault));
        writer = Thread.startVirtualThread(() -> write(fault));
    }

    @Override
    public boolean send(Object frame, CompletableFuture<AgentRuntime.ControlReceipt> receipt) {
        return writes.offer(new Write(JSON.writeValueAsBytes(frame), receipt));
    }

    private void read(Consumer<JsonNode> receive, Consumer<AgentRuntime.FailureCode> fault) {
        try (var input = new BufferedReader(new InputStreamReader(
                process.getInputStream(), StandardCharsets.UTF_8.newDecoder()))) {
            var frame = new StringBuilder();
            for (int ch; (ch = input.read()) != -1;) {
                if (ch == '\n') {
                    JsonNode message = JSON.readTree(frame.toString());
                    if (message == null || !message.isObject()) {
                        fault.accept(PROTOCOL_ERROR);
                        return;
                    }
                    receive.accept(message);
                    frame.setLength(0);
                } else {
                    if (frame.length() == MAX_FRAME) {
                        fault.accept(PROTOCOL_ERROR);
                        return;
                    }
                    frame.append((char) ch);
                }
            }
            fault.accept(frame.isEmpty() ? CONNECTION_LOST : PROTOCOL_ERROR);
        } catch (JacksonException | CharacterCodingException invalidFrame) {
            fault.accept(PROTOCOL_ERROR);
        } catch (IOException failure) {
            fault.accept(CONNECTION_LOST);
        }
    }

    private void write(Consumer<AgentRuntime.FailureCode> fault) {
        var output = process.getOutputStream();
        try {
            while (!Thread.currentThread().isInterrupted()) {
                Write next = writes.take();
                output.write(next.bytes());
                output.write('\n');
                output.flush();
                if (next.receipt() != null) next.receipt().complete(ACCEPTED);
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (IOException failure) {
            fault.accept(CONNECTION_LOST);
        }
    }

    @Override
    public void close() {
        List<ProcessHandle> children = process.descendants().toList();
        children.forEach(ProcessHandle::destroy);
        process.toHandle().destroy();
        try {
            if (!process.waitFor(250, TimeUnit.MILLISECONDS)) process.toHandle().destroyForcibly();
            children.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
            process.waitFor(500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            process.toHandle().destroyForcibly();
            children.forEach(ProcessHandle::destroyForcibly);
        } finally {
            reader.interrupt();
            writer.interrupt();
        }
    }

    private record Write(byte[] bytes, CompletableFuture<AgentRuntime.ControlReceipt> receipt) {}
}
