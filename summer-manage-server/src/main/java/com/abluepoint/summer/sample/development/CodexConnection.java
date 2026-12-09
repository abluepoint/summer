package com.abluepoint.summer.sample.development;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;

interface CodexConnection extends AutoCloseable {
    @FunctionalInterface
    interface Open {
        CodexConnection connect(Consumer<JsonNode> receive, Consumer<AgentRuntime.FailureCode> fault)
                throws IOException, InterruptedException;
    }

    boolean send(Object frame, CompletableFuture<AgentRuntime.ControlReceipt> receipt);

    @Override
    void close();
}
