package com.abluepoint.summer.sample.development;

import com.abluepoint.summer.sample.development.ManagedRuntimeDirectory.ManagedAppServer;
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
import java.util.HashMap;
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
    private final ManagedRuntimeDirectory runtimes;
    private final int port;
    private final String key;
    private final boolean managed;
    private final JsonMapper json = JsonMapper.builder().build();
    private Thread receiver;
    private Thread manager;

    private record Receiver(ManagedAppServer settings, Thread thread) {}

    RatholeCodexTransport(RemoteCodexChannel channel, ManagedRuntimeDirectory runtimes,
            @Value("${summer.development.execution.remote.rathole-port:0}") int port,
            @Value("${summer.development.execution.remote.rathole-key-file:}") String keyFile,
            @Value("${summer.development.execution.remote.managed-rathole:false}") boolean managed) throws IOException {
        this.channel = channel;
        this.runtimes = runtimes;
        this.port = port;
        this.managed = managed;
        this.key = port == 0 ? "" : Files.readString(Path.of(keyFile)).strip();
        if (port != 0 && (!channel.configured() || port < 1024 || port > 65535 || !key.matches("[0-9a-f]{64}")))
            throw new IllegalArgumentException("Invalid private rathole Codex transport configuration");
        if (port != 0) channel.useRathole();
    }

    @PostConstruct
    void start() {
        if (port != 0) receiver = Thread.ofVirtual().name("codex-rathole-receiver").start(() -> connect(channel, port, key));
        if (managed && channel.configured()) manager = Thread.ofVirtual().name("codex-rathole-manager").start(this::manage);
    }

    @PreDestroy
    void stop() {
        if (receiver != null) receiver.interrupt();
        if (manager != null) manager.interrupt();
    }

    private void manage() {
        var receivers = new HashMap<String, Receiver>();
        try {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    var desired = runtimes.managedAppServers(channel.owner().tenantId());
                    receivers.entrySet().removeIf(entry -> {
                        var old = entry.getValue();
                        if (old.thread().isAlive() && desired.contains(old.settings())) return false;
                        old.thread().interrupt();
                        channel.removeManaged(entry.getKey());
                        return true;
                    });
                    for (var settings : desired) {
                        if (receivers.containsKey(settings.id())) continue;
                        var link = channel.addManaged(settings);
                        Thread thread = Thread.ofVirtual().name("codex-rathole-" + settings.id())
                                .start(() -> connect(link, settings.port(), settings.key()));
                        receivers.put(settings.id(), new Receiver(settings, thread));
                    }
                } catch (org.springframework.dao.DataAccessException | org.springframework.transaction.TransactionException unavailable) {
                    // Keep existing connections through a temporary configuration store outage.
                }
                Thread.sleep(1000);
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } finally {
            receivers.forEach((id, active) -> {
                active.thread().interrupt();
                channel.removeManaged(id);
            });
        }
    }

    private void connect(RemoteCodexChannel link, int port, String key) {
        while (!Thread.currentThread().isInterrupted()) {
            try (var socket = new Socket()) {
                socket.connect(new InetSocketAddress("127.0.0.1", port), 2000);
                socket.setTcpNoDelay(true);
                socket.setSoTimeout(15000);
                exchange(socket, link, key);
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

    private void exchange(Socket socket, RemoteCodexChannel link, String key) throws IOException {
        var in = new DataInputStream(socket.getInputStream());
        var out = new DataOutputStream(socket.getOutputStream());
        write(out, Map.of("key", key));
        var hello = read(in);
        // Only legacy Codex connectors may omit their provider.
        String provider = hello.has("provider") ? hello.path("provider").asString("")
                : AgentRuntime.Provider.CODEX_APP_SERVER.name();
        if (!link.provider().name().equals(provider)) throw new IOException("Runtime provider mismatch");
        var client = UUID.fromString(hello.path("client").asString(""));
        var resume = hello.path("session").isString() ? UUID.fromString(hello.path("session").asString()) : null;
        RemoteCodexChannel.Subscription subscription;
        try {
            subscription = runtimes.subscribeRathole(link, "Bearer " + hello.path("runtimeToken").asString(""), client, resume);
        } catch (IOException stale) {
            write(out, Map.of("reset", true));
            return;
        }
        write(out, Map.of("session", subscription.session()));
        link.setProjectFilesCredential(subscription, hello.path("projectFiles").asBoolean(false)
                ? org.apache.commons.codec.digest.DigestUtils.sha256Hex(hello.path("runtimeToken").asString("")) : null);
        var sender = Thread.ofVirtual().name("codex-rathole-sender").start(() -> send(socket, out, link, subscription));
        try {
            while (link.current(subscription)) {
                var input = json.treeToValue(read(in), RemoteCodexChannel.Batch.class);
                if (!client.equals(input.client()) || !subscription.session().equals(input.session()))
                    throw new IOException("Rathole Codex connector identity changed");
                write(out, Map.of("ack", link.receive(input)));
            }
        } finally {
            link.setProjectFilesCredential(subscription, null);
            sender.interrupt();
        }
    }

    private void send(Socket socket, DataOutputStream out, RemoteCodexChannel link, RemoteCodexChannel.Subscription subscription) {
        long cursor = subscription.cursor();
        try {
            while (link.current(subscription)) {
                var command = link.next(subscription, cursor);
                if (!link.current(subscription)) break;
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
