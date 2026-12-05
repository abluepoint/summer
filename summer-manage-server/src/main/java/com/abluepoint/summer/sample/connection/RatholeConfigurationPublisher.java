package com.abluepoint.summer.sample.connection;

import com.abluepoint.summer.common.response.ApiResponse;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "spring.flyway.enabled", havingValue = "true", matchIfMissing = true)
class RatholeConfigurationPublisher {
    private static final Logger LOG = LoggerFactory.getLogger(RatholeConfigurationPublisher.class);
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final RatholeConnections connections;
    private final RatholeManagementOrigins origins;
    private final ObjectMapper json;
    private final RatholePeerOrigins peers;

    RatholeConfigurationPublisher(RatholeConnections connections, RatholeManagementOrigins origins, ObjectMapper json,
            RatholePeerOrigins peers) {
        this.connections = connections;
        this.origins = origins;
        this.json = json;
        this.peers = peers;
    }

    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler ratholeConfigScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("rathole-config-");
        return scheduler;
    }

    @Scheduled(fixedDelayString = "${summer.sample.rathole.push-interval-ms:5000}",
            scheduler = "ratholeConfigScheduler")
    void push() {
        var requests = connections.peerTargets();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var request : requests) executor.execute(() -> syncPeer(request));
        }
        var deliveries = connections.configurationSnapshot();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var delivery : deliveries) executor.execute(() -> deliver(delivery));
        }
    }

    private void syncPeer(RatholeConnections.PeerTarget target) {
        RatholeConnections.PeerStatus status = null;
        try {
            String endpoint = peers.endpoint(target.remoteUrl()) + "/" + target.requestId();
            var body = new PeerRequest(target.name(), target.remoteUrl(), target.purpose(), target.action());
            var request = HttpRequest.newBuilder(URI.create(endpoint)).timeout(Duration.ofSeconds(3))
                    .header("Authorization", "Bearer " + connections.peerProof(target))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
            var pending = http.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
            try {
                var response = pending.get(3, TimeUnit.SECONDS);
                if (response.statusCode() == 200 && response.body().length <= 8192) {
                    var reply = json.readValue(response.body(), new TypeReference<ApiResponse<RatholeConnections.PeerStatus>>() {});
                    if (reply.success() && RatholeConnections.validPeerStatus(reply.data(), Instant.now())) status = reply.data();
                }
            } finally {
                pending.cancel(true);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return;
        } catch (ExecutionException | TimeoutException | RuntimeException unavailable) {
            // A stale lease is handled below without logging credentials or repeated connection failures.
        }
        try {
            connections.recordPeer(target, status);
        } catch (RuntimeException failure) {
            LOG.warn("Could not record rathole peer configuration for {}", target.clientId());
        }
    }

    private record PeerRequest(String name, String remoteUrl, String purpose, String action) {}

    private void deliver(RatholeConnections.Delivery delivery) {
        var target = delivery.target();
        var config = delivery.config();
        String error;
        try {
            String origin = origins.requireAllowed(target.origin());
            var body = new Command(delivery.revision(), config.mode(), config.state(), config.toml());
            var request = HttpRequest.newBuilder(URI.create(origin + "/v1/config"))
                    .timeout(Duration.ofSeconds(4))
                    .header("Authorization", "Bearer " + connections.managementToken(target))
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (var ignored = response.body()) {
                error = response.statusCode() == 204 ? null : "HTTP_" + response.statusCode();
            }
        } catch (HttpTimeoutException failure) {
            error = "TIMEOUT";
        } catch (IOException failure) {
            error = "UNREACHABLE";
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return;
        } catch (RuntimeException failure) {
            error = "CONFIGURATION";
        }
        try {
            connections.recordDelivery(delivery, error);
        } catch (RuntimeException failure) {
            LOG.warn("Could not record rathole configuration delivery for {}", target.id());
        }
    }

    record Command(long revision, String mode, String state, String toml) {}
}
