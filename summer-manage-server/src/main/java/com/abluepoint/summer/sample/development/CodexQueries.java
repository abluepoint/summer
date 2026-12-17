package com.abluepoint.summer.sample.development;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.NullNode;

final class CodexQueries implements AutoCloseable {
    private final ArrayBlockingQueue<JsonNode> responses = new ArrayBlockingQueue<>(4);
    private final long deadline;
    private int id;

    private final CodexConnection connection;

    CodexQueries(CodexConnection.Open open) throws IOException, InterruptedException {
        this(open, Duration.ofSeconds(12), false);
    }

    CodexQueries(CodexConnection.Open open, Duration timeout, boolean experimentalApi) throws IOException, InterruptedException {
        this(open, timeout, experimentalApi, true);
    }

    static CodexQueries connectorQuery(CodexConnection.Open open, Duration timeout) throws IOException, InterruptedException {
        return new CodexQueries(open, timeout, false, false);
    }

    private CodexQueries(CodexConnection.Open open, Duration timeout, boolean experimentalApi, boolean initialize)
            throws IOException, InterruptedException {
        deadline = System.nanoTime() + timeout.toNanos();
        connection = open.connect(this::receive, code -> responses.offer(NullNode.getInstance()));
        if (!initialize) return;
        try {
            call("initialize", Map.of("clientInfo", Map.of("name", "summer_development", "version", "1.0.0"),
                    "capabilities", Map.of("experimentalApi", experimentalApi)));
            connection.send(Map.of("method", "initialized"), null);
        } catch (IOException | InterruptedException | RuntimeException e) {
            close();
            throw e;
        }
    }

    @Override public void close() { connection.close(); }

    private void receive(JsonNode frame) {
        if (frame.has("id") && !frame.has("method")) responses.offer(frame);
    }

    JsonNode call(String method, Map<String, ?> params) throws IOException, InterruptedException {
        if (!connection.send(Map.of("id", ++id, "method", method, "params", params), null))
            throw new IOException("Cannot send catalog request");
        long remaining = deadline - System.nanoTime();
        if (method.startsWith("summer/file/")) remaining = Math.min(remaining, TimeUnit.SECONDS.toNanos(30));
        JsonNode reply = responses.poll(remaining, TimeUnit.NANOSECONDS);
        if (reply == null || reply.path("id").asInt(-1) != id || !reply.path("result").isObject())
            throw new IOException("Catalog request unavailable");
        return reply.path("result");
    }
}
