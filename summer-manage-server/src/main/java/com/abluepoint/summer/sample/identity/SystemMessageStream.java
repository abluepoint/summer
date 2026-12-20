package com.abluepoint.summer.sample.identity;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Only invalidations travel over SSE. Every snapshot requires a fresh authenticated GET. */
@Component
final class SystemMessageStream {
    record Changed(long accountId) {}
    private static final String CHANNEL = "summer:system-messages:changed";
    private final String node = UUID.randomUUID() + ":";
    private final StringRedisTemplate relay;
    private final Set<Client> clients = ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.ScheduledExecutorService clock =
            Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("inbox-heartbeat").factory());

    SystemMessageStream(@Qualifier("realtimeMessageListenerContainer") ObjectProvider<RedisMessageListenerContainer> containers,
                        ObjectProvider<StringRedisTemplate> redis) {
        var container = containers.getIfAvailable();
        relay = container == null ? null : redis.getObject();
        if (container != null) {
            container.addMessageListener((message, pattern) -> {
                String value = new String(message.getBody(), StandardCharsets.UTF_8);
                if (value.startsWith(node) || value.indexOf(':') != node.length() - 1) return;
                if (value.substring(node.length()).equals("navigation")) {
                    clients.forEach(Client::navigation);
                    return;
                }
                try { notifyLocal(Long.parseLong(value.substring(node.length()))); }
                catch (NumberFormatException ignored) { /* malformed signal */ }
            }, new ChannelTopic(CHANNEL));
        }
        clock.scheduleWithFixedDelay(() -> clients.forEach(c -> c.signal(false)), 15, 15, TimeUnit.SECONDS);
    }

    SseEmitter subscribe(long accountId, BooleanSupplier valid) throws IOException {
        var client = new Client(accountId, valid);
        var stream = client.stream;
        stream.onCompletion(() -> clients.remove(client));
        stream.onError(error -> clients.remove(client));
        stream.onTimeout(() -> clients.remove(client));
        clients.add(client);
        try {
            stream.send(SseEmitter.event().name("ready").data("1"));
            return stream;
        } catch (IOException | RuntimeException failure) {
            clients.remove(client);
            throw failure;
        }
    }

    @TransactionalEventListener(fallbackExecution = true)
    void changed(Changed event) {
        notifyLocal(event.accountId());
        if (relay != null) Thread.startVirtualThread(() -> {
            try { relay.convertAndSend(CHANNEL, node + event.accountId()); }
            catch (RuntimeException failure) {
                LoggerFactory.getLogger(SystemMessageStream.class).warn("Inbox relay unavailable", failure);
            }
        });
    }

    @TransactionalEventListener(fallbackExecution = true)
    void navigationChanged(com.abluepoint.summer.sample.resource.PluginPublications.NavigationChanged event) {
        clients.forEach(Client::navigation);
        if (relay != null) Thread.startVirtualThread(() -> {
            try { relay.convertAndSend(CHANNEL, node + "navigation"); }
            catch (RuntimeException failure) {
                LoggerFactory.getLogger(SystemMessageStream.class).warn("Navigation relay unavailable");
            }
        });
    }

    private void notifyLocal(long accountId) {
        clients.forEach(client -> {
            if (client.accountId == accountId) client.signal(true);
        });
    }

    @PreDestroy
    void stop() {
        clock.shutdownNow();
        clients.forEach(client -> client.stream.complete());
        clients.clear();
    }

    // One writer per connection. A slow browser cannot hold up a sender or queue unbounded events.
    private final class Client {
        final long accountId;
        final BooleanSupplier valid;
        final SseEmitter stream = new SseEmitter(TimeUnit.MINUTES.toMillis(5));
        final AtomicBoolean dirty = new AtomicBoolean();
        final AtomicBoolean navigation = new AtomicBoolean();
        void navigation() {
            navigation.set(true);
            signal(false);
        }

        final AtomicBoolean writing = new AtomicBoolean();

        Client(long accountId, BooleanSupplier valid) {
            this.accountId = accountId;
            this.valid = valid;
        }

        void signal(boolean changed) {
            if (changed) dirty.set(true);
            if (!writing.compareAndSet(false, true)) return;
            Thread.startVirtualThread(() -> {
                try {
                    if (!valid.getAsBoolean()) {
                        clients.remove(this);
                        stream.complete();
                        return;
                    }
                    if (navigation.getAndSet(false)) stream.send(SseEmitter.event().name("navigation").data("1"));
                    stream.send(dirty.getAndSet(false) ? SseEmitter.event().name("changed").data("1")
                            : SseEmitter.event().comment("keepalive"));
                } catch (IOException | RuntimeException failure) {
                    clients.remove(this);
                    stream.complete();
                } finally {
                    writing.set(false);
                    if ((dirty.get() || navigation.get()) && clients.contains(this)) signal(false);
                }
            });
        }
    }
}
