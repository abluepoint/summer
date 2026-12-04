package com.abluepoint.summer.sample.connection;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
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

    RatholeConfigurationPublisher(RatholeConnections connections, RatholeManagementOrigins origins, ObjectMapper json) {
        this.connections = connections;
        this.origins = origins;
        this.json = json;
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
        var deliveries = connections.configurationSnapshot();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var delivery : deliveries) executor.execute(() -> deliver(delivery));
        }
    }

    private void deliver(RatholeConnections.Delivery delivery) {
        var target = delivery.target();
        var config = delivery.config();
        String error;
        try {
            String origin = origins.requireAllowed(target.origin());
            var body = new Command(delivery.revision(), config.mode(), config.state(), config.toml(),
                    config.pairingCode(), config.expiresAt() == null ? null : config.expiresAt().toString());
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

    record Command(long revision, String mode, String state, String toml, String pairingCode, String expiresAt) {}
}
