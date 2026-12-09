package com.abluepoint.summer.sample.development;

import com.abluepoint.summer.sample.runtimeconnection.RuntimeConnectionService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Connects only to the private, loopback forwarding port managed by rathole. */
@Component
final class RatholeCodexTransport {
    private static final int MAX_FRAME = 8 * 1024 * 1024;
    private final RemoteCodexChannel channel;
    private final RuntimeConnectionService runtimes;
    private final int port;
    private final String key;
    private final JsonMapper json = JsonMapper.builder().build();
    private Thread receiver;

    RatholeCodexTransport(RemoteCodexChannel channel, RuntimeConnectionService runtimes,
            @Value("${summer.development.execution.remote.rathole-port:0}") int port,
            @Value("${summer.development.execution.remote.rathole-key-file:}") String keyFile) throws IOException {
        this.channel = channel;
        this.runtimes = runtimes;
        this.port = port;
        this.key = port == 0 ? "" : Files.readString(Path.of(keyFile)).strip();
        if (port != 0 && (!channel.configured() || port < 1024 || port > 65535 || !key.matches("[0-9a-f]{64}")))
            throw new IllegalArgumentException("Invalid private rathole Codex transport configuration");
        if (port != 0) channel.useRathole();
    }

    @PostConstruct
    void start() {
        if (port != 0) receiver = Thread.ofVirtual().name("codex-rathole-receiver").start(this::connect);
    }

    @PreDestroy
    void stop() {
        if (receiver != null) receiver.interrupt();
    }

    private void connect() {
        while (!Thread.currentThread().isInterrupted()) {
            try (var socket = new Socket()) {
                socket.connect(new InetSocketAddress("127.0.0.1", port), 2000);
                socket.setTcpNoDelay(true);
                socket.setSoTimeout(15000);
                exchange(socket);
            } catch (IOException | IllegalArgumentException | AccessDeniedException | ResponseStatusException disconnected) {
                // The existing session remains resumable during a short tunnel interruption.
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void exchange(Socket socket) throws IOException {
        var in = new DataInputStream(socket.getInputStream());
        var out = new DataOutputStream(socket.getOutputStream());
        write(out, Map.of("key", key));
        var hello = read(in);
        var tenant = runtimes.executionTenant(channel.runtimeId(), "Bearer " + hello.path("runtimeToken").asString(""));
        if (!channel.owner().enterprise().equals(tenant)) throw new AccessDeniedException("Codex connector tenant mismatch");
        var client = UUID.fromString(hello.path("client").asString(""));
        var resume = hello.path("session").isString() ? UUID.fromString(hello.path("session").asString()) : null;
        RemoteCodexChannel.Subscription subscription;
        try {
            subscription = channel.subscribe(client, resume);
        } catch (IOException stale) {
            write(out, Map.of("reset", true));
            return;
        }
        write(out, Map.of("session", subscription.session()));
        var sender = Thread.ofVirtual().name("codex-rathole-sender").start(() -> send(socket, out, subscription));
        try {
            while (channel.current(subscription)) {
                var input = json.treeToValue(read(in), RemoteCodexChannel.Batch.class);
                if (!client.equals(input.client()) || !subscription.session().equals(input.session()))
                    throw new IOException("Rathole Codex connector identity changed");
                write(out, Map.of("ack", channel.receive(input)));
            }
        } finally {
            sender.interrupt();
        }
    }

    private void send(Socket socket, DataOutputStream out, RemoteCodexChannel.Subscription subscription) {
        long cursor = subscription.cursor();
        try {
            while (channel.current(subscription)) {
                var command = channel.next(subscription, cursor);
                if (!channel.current(subscription)) break;
                write(out, command == null ? Map.of("ping", true) : Map.of("command", command));
                if (command != null) cursor = command.sequence();
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (IOException disconnected) {
            // The receive loop reconnects after the socket closes.
        } finally {
            try {
                socket.close();
            } catch (IOException ignored) { }
        }
    }

    private JsonNode read(DataInputStream in) throws IOException {
        int size = in.readInt();
        if (size < 1 || size > MAX_FRAME) throw new IOException("Invalid rathole Codex frame size");
        byte[] payload = in.readNBytes(size);
        if (payload.length != size) throw new EOFException("Incomplete rathole Codex frame");
        return json.readTree(payload);
    }

    private void write(DataOutputStream out, Object value) throws IOException {
        byte[] payload = json.writeValueAsBytes(value);
        if (payload.length > MAX_FRAME) throw new IOException("Rathole Codex frame too large");
        synchronized (out) {
            out.writeInt(payload.length);
            out.write(payload);
            out.flush();
        }
    }
}
