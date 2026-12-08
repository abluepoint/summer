package com.abluepoint.summer.sample.runtimeconnection;

import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Registered connections served by the Codex execution process on this host. */
@Service
@EnableConfigurationProperties(LocalExecutionRuntimes.Settings.class)
@Transactional(readOnly = true)
public class LocalExecutionRuntimes {
    @ConfigurationProperties("summer.development.execution")
    public record Settings(List<Binding> localRuntimes) {}
    public record Binding(UUID id, Path root, String owner) {}
    public record Option(UUID id, String name, String workspace, int maxConcurrency, String repositoryId, String repositoryDirectory) {
        public Option(UUID id, String name, String workspace, int maxConcurrency) {
            this(id, name, workspace, maxConcurrency, null, null);
        }
    }

    private final EntityManager entities;
    private final Map<UUID, Binding> bindings;

    public LocalExecutionRuntimes(EntityManager entities, Settings settings) throws IOException {
        this.entities = entities;
        var local = new LinkedHashMap<UUID, Binding>();
        for (var binding : Objects.requireNonNullElse(settings.localRuntimes(), List.<Binding>of())) {
            if (binding.id() == null || binding.root() == null || !binding.root().isAbsolute()
                    || !Files.isDirectory(binding.root()) || local.containsKey(binding.id()))
                throw new IllegalArgumentException("Invalid local execution runtime binding");
            local.put(binding.id(), new Binding(binding.id(), binding.root().toRealPath(), binding.owner()));
        }
        bindings = Map.copyOf(local);
    }

    public List<Path> roots() {
        return bindings.values().stream().map(Binding::root).distinct().toList();
    }

    public boolean configuredFor(String subject) {
        return bindings.values().stream().anyMatch(binding -> visible(binding, subject));
    }

    private boolean visible(Binding binding, String subject) {
        return binding.owner() == null || binding.owner().isBlank() || binding.owner().equals(subject);
    }

    private List<RuntimeConnection> online(String enterprise, String subject) {
        var ids = bindings.values().stream().filter(b -> visible(b, subject)).map(b -> b.id().toString()).toList();
        if (ids.isEmpty()) return List.of();
        Instant now = Instant.now();
        return entities.createQuery("""
                from RuntimeConnection r where r.enterpriseId = :enterprise and r.id in :ids
                and r.provider = 'CODEX_APP_SERVER' and r.enabled = true and r.maintenance = false order by r.name, r.id
                """, RuntimeConnection.class).setParameter("enterprise", enterprise).setParameter("ids", ids)
                .getResultList().stream().filter(r -> enterprise.equals(r.enterpriseId)
                        && "ONLINE".equals(RuntimeConnectionService.view(r, now).status())).toList();
    }

    public OptionalInt maxConcurrency(String enterprise, String subject, UUID id) {
        return online(enterprise, subject).stream().filter(r -> id.toString().equals(r.id))
                .mapToInt(r -> r.maxConcurrency).findFirst();
    }

    public List<Option> choices(String enterprise, String subject) {
        var result = new ArrayList<Option>();
        for (var runtime : online(enterprise, subject)) {
            if (runtime.localDirectory == null) continue;
            UUID id = UUID.fromString(runtime.id);
            try {
                Path directory = Path.of(runtime.localDirectory);
                if (!directory.isAbsolute()) continue;
                Path actual = directory.toRealPath();
                if (actual.startsWith(bindings.get(id).root()) && Files.isDirectory(actual))
                    result.add(new Option(id, runtime.name, actual.toString(), runtime.maxConcurrency, runtime.repositoryId, runtime.repositoryDirectory));
            } catch (IOException | InvalidPathException unavailable) {
                // The local directory must be reachable on this execution host.
            }
        }
        return List.copyOf(result);
    }
}
