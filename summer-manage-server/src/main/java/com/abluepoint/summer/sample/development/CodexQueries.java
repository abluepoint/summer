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

    private final CodexStdio stdio;

    CodexQueries(ProcessBuilder builder) throws IOException, InterruptedException {
        this(builder, Duration.ofSeconds(12), false);
    }

    CodexQueries(ProcessBuilder builder, Duration timeout, boolean experimentalApi) throws IOException, InterruptedException {
        deadline = System.nanoTime() + timeout.toNanos();
        stdio = new CodexStdio(builder, this::receive, code -> responses.offer(NullNode.getInstance()));
        try {
            call("initialize", Map.of("clientInfo", Map.of("name", "summer_development", "version", "1.0.0"),
                    "capabilities", Map.of("experimentalApi", experimentalApi)));
            stdio.send(Map.of("method", "initialized"), null);
        } catch (IOException | InterruptedException | RuntimeException e) {
            close();
            throw e;
        }
    }

    @Override public void close() { stdio.close(); }

    private void receive(JsonNode frame) {
        if (frame.has("id") && !frame.has("method")) responses.offer(frame);
    }

    JsonNode call(String method, Map<String, ?> params) throws IOException, InterruptedException {
        if (!stdio.send(Map.of("id", ++id, "method", method, "params", params), null))
            throw new IOException("Cannot send catalog request");
        JsonNode reply = responses.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        if (reply == null || reply.path("id").asInt(-1) != id || !reply.path("result").isObject())
            throw new IOException("Catalog request unavailable");
        return reply.path("result");
    }
}
