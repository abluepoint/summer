package com.abluepoint.summer.sample.runtimeconnection;

import com.abluepoint.summer.sample.development.ExecutionRuntimeDirectory;
import com.abluepoint.summer.sample.development.AgentRuntime;
import com.abluepoint.summer.sample.development.RemoteCodexChannel;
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

/** User-scoped directory for the configured execution transport. */
@Service
@EnableConfigurationProperties(LocalExecutionRuntimes.Settings.class)
@Transactional(readOnly = true)
public class LocalExecutionRuntimes implements ExecutionRuntimeDirectory {
    @ConfigurationProperties("summer.development.execution")
    public record Settings(List<Binding> localRuntimes) {}
    public record Binding(UUID id, Path root, String owner) {}
    private final EntityManager entities;
    private final Map<UUID, Binding> bindings;

    private final RuntimeAccess access;
    private final RemoteCodexChannel remote;

    public LocalExecutionRuntimes(EntityManager entities, Settings settings, RuntimeAccess access,
                                  RemoteCodexChannel remote) throws IOException {
        this.access = access;
        this.remote = remote;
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

    @Override
    public AgentRuntime executor(UUID id, AgentRuntime.Provider provider, AgentRuntime fallback) {
        if (!remote.configured()) return ExecutionRuntimeDirectory.super.executor(id, provider, fallback);
        return remote.executor(id, provider, fallback);
    }

    public List<Path> roots() {
        return bindings.values().stream().map(Binding::root).distinct().toList();
    }

    public boolean configured() {
        // An empty grant list must never fall back to the unbound deployment workspace.
        return remote.configured() || !bindings.isEmpty();
    }

    public Set<UUID> authorized(String enterprise, String subject) {
        var granted = access.authorized(enterprise, subject);
        if (remote.configured()) return granted;
        var allowed = new HashSet<UUID>();
        for (var binding : bindings.values())
            if (visible(binding, subject) && granted.contains(binding.id())) allowed.add(binding.id());
        return Set.copyOf(allowed);
    }

    private boolean visible(Binding binding, String subject) {
        return binding.owner() == null || binding.owner().isBlank() || binding.owner().equals(subject);
    }

    private List<RuntimeConnection> online(String enterprise, Set<UUID> allowed) {
        var ids = allowed.stream().map(UUID::toString).toList();
        if (ids.isEmpty()) return List.of();
        Instant now = Instant.now();
        return entities.createQuery("""
                from RuntimeConnection r where r.tenantId = :enterprise and r.id in :ids
                and r.provider = 'CODEX_APP_SERVER' and r.enabled = true and r.maintenance = false order by r.name, r.id
                """, RuntimeConnection.class).setParameter("enterprise", enterprise).setParameter("ids", ids)
                .getResultList().stream().filter(r -> enterprise.equals(r.tenantId)
                        && "ONLINE".equals(RuntimeConnectionService.view(r, now).status())).toList();
    }

    public OptionalInt maxConcurrency(String enterprise, String subject, UUID id) {
        if (remote.configured()) return choices(enterprise, subject).stream().filter(r -> id.equals(r.id()))
                .mapToInt(Option::maxConcurrency).findFirst();
        return online(enterprise, authorized(enterprise, subject)).stream().filter(r -> id.toString().equals(r.id))
                .mapToInt(r -> r.maxConcurrency).findFirst();
    }

    public List<Option> choices(String enterprise, String subject) {
        var allowed = authorized(enterprise, subject);
        if (remote.configured()) return remote.onlineChoices(enterprise, allowed);
        var result = new ArrayList<Option>();
        for (var runtime : online(enterprise, allowed)) {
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
