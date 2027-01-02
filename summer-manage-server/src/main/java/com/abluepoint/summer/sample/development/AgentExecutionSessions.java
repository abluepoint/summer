package com.abluepoint.summer.sample.development;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import com.abluepoint.summer.sample.identity.AgentTaskNotifications;
import com.fasterxml.jackson.annotation.JsonInclude;
import static com.abluepoint.summer.sample.development.AgentRuntime.*;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BinaryOperator;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@Configuration(proxyBeanMethods = false)
class AgentExecutionConfiguration {
    @Bean
    AgentExecutionProfiles agentExecutionProfiles(
            ExecutionRuntimeDirectory runtimes,
            RemoteCodexChannel remote,
            ExecutionProjects projects,
            @Value("${summer.development.execution.tenant-id:${summer.development.execution.enterprise-id:}}") String enterprise,
            @Value("${summer.development.execution.workspace:}") String workspace,
            @Value("${summer.development.execution.executable:}") String executable,
            @Value("${summer.development.execution.codex-home:}") String home,
            @Value("${summer.development.execution.desktop-workspace:}") String desktopWorkspace,
            @Value("${summer.development.execution.desktop-owner:}") String desktopOwner,
            @Value("${summer.development.execution.shared-app-server:false}") boolean sharedAppServer,
            @Value("${summer.development.execution.remote.allow-full-access:false}") boolean remoteFullAccess,
            @Value("${summer.development.execution.workspace-write:false}") boolean writable) throws IOException {
        if (remote.configured()) {
            var owner = remote.owner();
            var codex = new CodexAppServerRuntime(remote.workspace(), remote.roots(),
                    writable ? CodexAppServerRuntime.Sandbox.WORKSPACE_WRITE : CodexAppServerRuntime.Sandbox.READ_ONLY, remote);
            return new AgentExecutionProfiles(owner, new AgentExecutionSessions("", null, null, false),
                    new AgentExecutionSessions(owner.tenantId(), remote.workspace(), codex, writable, owner.subject(),
                            codex.desktopHistory(), runtimes, remoteFullAccess, projects));
        }
        if (enterprise.isBlank() || executable.isBlank() || workspace.isBlank() || home.isBlank())
            return new AgentExecutionProfiles(null, new AgentExecutionSessions("", null, null, false), null);
        Path root = Path.of(workspace).toRealPath();
        var active = new CodexAppServerRuntime.ActiveRuns();
        if (sharedAppServer && desktopOwner.isBlank())
            throw new IllegalArgumentException("A shared Codex App Server requires a desktop owner");
        var base = sessions(enterprise, root, executable, home, writable, desktopOwner, runtimes, active, false, projects);
        var shared = desktopOwner.isBlank() || desktopWorkspace.isBlank() && !sharedAppServer ? base :
                sessions(enterprise, desktopWorkspace.isBlank() ? root : Path.of(desktopWorkspace).toRealPath(),
                        executable, home, writable, desktopOwner, runtimes, active, sharedAppServer, projects);
        return new AgentExecutionProfiles(new AgentExecutionSessions.Owner(enterprise, desktopOwner), base, shared);
    }

    private AgentExecutionSessions sessions(String enterprise, Path root, String executable, String home,
                                            boolean writable, String desktopOwner, ExecutionRuntimeDirectory runtimes,
                                            CodexAppServerRuntime.ActiveRuns active, boolean sharedAppServer,
                                            ExecutionProjects projects) throws IOException {
        var runtime = new CodexAppServerRuntime("web", Path.of(executable), root, Path.of(home),
                writable ? CodexAppServerRuntime.Sandbox.WORKSPACE_WRITE : CodexAppServerRuntime.Sandbox.READ_ONLY,
                Map.of("PATH", System.getenv().getOrDefault("PATH", "/usr/bin:/bin")), runtimes.roots(), active,
                CodexPredictionConfig::read, sharedAppServer);
        return new AgentExecutionSessions(enterprise, root, runtime, writable, desktopOwner, runtime.desktopHistory(), runtimes, false, projects);
    }
}

record AgentExecutionProfiles(AgentExecutionSessions.Owner desktopOwner, AgentExecutionSessions base,
                              AgentExecutionSessions desktop) implements AutoCloseable {
    @Override public void close() {
        base.clearAttachments();
        if (desktop != null && desktop != base) desktop.clearAttachments();
    }
    AgentExecutionSessions forOwner(AgentExecutionSessions.Owner owner) {
        if (desktop != null && desktop.remoteProfile() && desktopOwner.tenantId().equals(owner.tenantId()))
            return desktop;
        return owner.equals(desktopOwner) ? desktop : base;
    }
}

final class AgentExecutionSessions {
    // Callbacks only signal pending work. Never perform socket I/O under the chat lock.
    interface Listener { void changed(Owner owner, UUID chatId, boolean lifecycle); }
    final Set<Listener> listeners = new java.util.concurrent.CopyOnWriteArraySet<>();

    synchronized TurnUpdate snapshot(Owner owner, UUID chatId, UUID turnId, long revision) {
        return owned(owner, chatId).update(turnId, revision);
    }

    record Owner(String tenantId, String subject) {}
    record ReadState(boolean unread, String revision) {}
    record Summary(UUID id, String title, Instant updatedAt, String workspace, UUID runtimeId, UUID projectId, boolean readOnly,
                   Boolean desktopRunning, boolean serverRunning, boolean writerBusy, ReadState readState,
                   @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean projectHistory) {
        Summary(UUID id, String title, Instant updatedAt, String workspace, UUID runtimeId, UUID projectId,
                boolean readOnly, Boolean desktopRunning, boolean serverRunning, boolean writerBusy, ReadState readState) {
            this(id, title, updatedAt, workspace, runtimeId, projectId, readOnly, desktopRunning, serverRunning, writerBusy, readState, false);
        }
        Summary(UUID id, String title, Instant updatedAt, String workspace, UUID runtimeId, UUID projectId,
                boolean readOnly, Boolean desktopRunning, boolean serverRunning, boolean writerBusy) {
            this(id, title, updatedAt, workspace, runtimeId, projectId, readOnly, desktopRunning, serverRunning, writerBusy, null);
        }
        Summary(UUID id, String title, Instant updatedAt, String workspace, UUID runtimeId, UUID projectId,
                boolean readOnly, Boolean desktopRunning, boolean serverRunning) {
            this(id, title, updatedAt, workspace, runtimeId, projectId, readOnly, desktopRunning, serverRunning, false);
        }
        Summary withDesktopRunning(boolean running) {
            return new Summary(id, title, updatedAt, workspace, runtimeId, projectId, readOnly, running, serverRunning, writerBusy, readState, projectHistory);
        }
        Summary withReadState(ReadState state) {
            return new Summary(id, title, updatedAt, workspace, runtimeId, projectId, readOnly, desktopRunning, serverRunning, writerBusy, state, projectHistory);
        }
        Summary withRuntime(UUID runtime) {
            return Objects.equals(runtimeId, runtime) ? this : new Summary(id, title, updatedAt, workspace,
                    runtime, projectId, readOnly, desktopRunning, serverRunning, writerBusy, readState, projectHistory);
        }
        Summary inProject(UUID runtime) {
            return new Summary(id, title, updatedAt, workspace, runtime, projectId, false, desktopRunning,
                    serverRunning, writerBusy, readState, true);
        }
        Summary(UUID id, String title, Instant updatedAt, String workspace, UUID runtimeId, UUID projectId) {
            this(id, title, updatedAt, workspace, runtimeId, projectId, false, null, false);
        }
        Summary(UUID id, String title, Instant updatedAt, String workspace, UUID runtimeId) {
            this(id, title, updatedAt, workspace, runtimeId, null);
        }
        Summary(UUID id, String title, Instant updatedAt) { this(id, title, updatedAt, null, null); }
    }
    record Index(boolean available, boolean writable, String workspace, List<Summary> sessions, ModelCatalog models, List<PermissionPolicy> permissionPolicies,
                 List<ExecutionRuntimeDirectory.Option> runtimes, boolean suggestedPromptsAvailable, List<ExecutionProjects.Project> projects, boolean codexImportAvailable,
                 boolean chatBranchAvailable, List<UUID> pinnedProjectIds, Map<UUID, ModelCatalog> runtimeModels) {}
    record Approval(UUID id, String action, String summary) {}
    record Suggestion(String text) {}
    record Turn(UUID id, String prompt, String model, String effort, String text, String step, String status, String error,
                long seconds, List<Approval> approvals, List<TurnAttachments.Preview> attachments, List<StepChanged> steps,
                String promptSource, boolean hasInlineMessages) {
        public boolean isStepsDeferred() { return steps == null; }
        Turn(UUID id, String prompt, String model, String effort, String text, String step, String status, String error,
             long seconds, List<Approval> approvals, List<TurnAttachments.Preview> attachments, List<StepChanged> steps) {
            this(id, prompt, model, effort, text, step, status, error, seconds, approvals, attachments, steps,
                    null, steps != null && steps.stream().anyMatch(CodexMessages::conversation));
        }
        Turn(UUID id, String prompt, String model, String effort, String text, String step, String status, String error, long seconds, List<Approval> approvals) {
            this(id, prompt, model, effort, text, step, status, error, seconds, approvals, List.of(), null);
        }
    }
    record Detail(Summary session, List<Turn> turns, PermissionPolicy permissionPolicy, ContextUsage contextUsage, Long liveRevision,
                  @JsonInclude(JsonInclude.Include.NON_NULL) Map<String, ShellCommand> commands) {
        Detail(Summary session, List<Turn> turns, PermissionPolicy permissionPolicy, ContextUsage contextUsage, Long liveRevision) {
            this(session, turns, permissionPolicy, contextUsage, liveRevision, null);
        }
        Detail(Summary session, List<Turn> turns, PermissionPolicy permissionPolicy, ContextUsage contextUsage) {
            this(session, turns, permissionPolicy, contextUsage, null);
        }
        Detail(Summary session, List<Turn> turns) { this(session, turns, PermissionPolicy.ASK, null); }

        Detail withCommands(UUID turnId, String stepId) {
            var selected = turns.stream().filter(t -> t.id().equals(turnId)).findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            var result = new LinkedHashMap<String, ShellCommand>();
            if (selected.steps() != null) for (var step : selected.steps()) {
                var shell = step.shell();
                if (shell == null) continue;
                if (stepId == null) {
                    result.put(step.stepId(), new ShellCommand(CodexSteps.clipped(shell.command(), 240), null, null));
                } else if (stepId.equals(step.stepId())) {
                    result.put(stepId, shell);
                }
            }
            if (stepId != null && result.isEmpty())
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "该命令没有可用的执行记录");
            return new Detail(session, turns, permissionPolicy, contextUsage, liveRevision, result);
        }
    }

    private static final int MAX_TEXT = 64 * 1024;
    private final boolean writable;
    private final boolean remoteFullAccess;
    private final String enterprise;
    private final Path workspace;
    private final AgentRuntime runtime;
    private final String desktopOwner;
    private final CodexDesktopHistory desktop;
    private final ExecutionProjects projectStore;
    private final ExecutionRuntimeDirectory runtimes;
    private final DeepSeekHistory deepSeek = new DeepSeekHistory();
    private final Map<UUID, Chat> chats = new HashMap<>();

    AgentExecutionSessions(String enterprise, Path workspace, AgentRuntime runtime, boolean writable) {
        this(enterprise, workspace, runtime, writable, "", null);
    }

    AgentExecutionSessions(String enterprise, Path workspace, AgentRuntime runtime, boolean writable,
                           String desktopOwner, CodexDesktopHistory desktop) {
        this(enterprise, workspace, runtime, writable, desktopOwner, desktop, null);
    }

    AgentExecutionSessions(String enterprise, Path workspace, AgentRuntime runtime, boolean writable,
                           String desktopOwner, CodexDesktopHistory desktop, ExecutionRuntimeDirectory runtimes) {
        this(enterprise, workspace, runtime, writable, desktopOwner, desktop, runtimes, false);
    }

    AgentExecutionSessions(String enterprise, Path workspace, AgentRuntime runtime, boolean writable,
                           String desktopOwner, CodexDesktopHistory desktop, ExecutionRuntimeDirectory runtimes,
                           boolean remoteFullAccess) {
        this(enterprise, workspace, runtime, writable, desktopOwner, desktop, runtimes, remoteFullAccess, null);
    }

    AgentExecutionSessions(String enterprise, Path workspace, AgentRuntime runtime, boolean writable,
                           String desktopOwner, CodexDesktopHistory desktop, ExecutionRuntimeDirectory runtimes,
                           boolean remoteFullAccess, ExecutionProjects projectStore) {
        this.projectStore = projectStore;
        this.remoteFullAccess = remoteFullAccess;
        this.runtimes = runtimes;
        this.desktopOwner = desktopOwner;
        this.desktop = desktop;
        this.writable = writable;
        this.enterprise = enterprise;
        this.workspace = workspace;
        this.runtime = runtime;
    }

    Index list(Owner owner) { return list(owner, List.of()); }

    Index list(Owner owner, List<ExecutionProjects.Project> projects) {
        boolean ready = runtime != null && enterprise.equals(owner.tenantId())
                && (!(runtime instanceof CodexAppServerRuntime codex) || codex.available());
        var options = runtime != null && enterprise.equals(owner.tenantId()) && hasBindings()
                ? runtimes.choices(enterprise, owner.subject()) : null;
        ready = ready && (options == null || !options.isEmpty());
        var desktopOptions = options == null ? null : options.stream()
                .filter(option -> option.capabilities().desktopHistory()).toList();
        boolean hasDesktop = ready && (desktopOptions == null ? desktop != null || runtime.provider() == Provider.CODEX_APP_SERVER
                : !desktopOptions.isEmpty());
        // Retain the legacy single catalog for old clients. Multiple Codex
        // connections can advertise different models even for the same owner.
        var runtimeModels = new LinkedHashMap<UUID, ModelCatalog>();
        ModelCatalog models = ModelCatalog.EMPTY;
        if (hasDesktop) {
            if (desktopOptions != null && runtime instanceof CodexAppServerRuntime codex && codex.remote()) {
                models = codex.models(desktopOptions.getFirst().id());
                if (desktopOptions.size() > 1) {
                    runtimeModels.put(desktopOptions.getFirst().id(), models);
                    for (var option : desktopOptions.subList(1, desktopOptions.size()))
                        runtimeModels.put(option.id(), codex.models(option.id()));
                }
            } else models = runtime.models();
        }
        var rows = new LinkedHashMap<String, Summary>();
        var pinnedProjectIds = new ArrayList<UUID>();
        Set<String> activeThreads = null;
        if (hasDesktop && sharesDesktop(owner)) {
            UUID primaryRuntime = resolvePrimaryRuntime(options);
            if (runtime instanceof CodexAppServerRuntime codex && codex.remote()) {
                if ((options == null || primaryRuntime != null) && codex.desktopAvailable()) {
                    var saved = projects;
                    var primary = saved.stream().filter(p -> p.runtimeId().equals(codex.primaryRuntimeId())).toList();
                    var snapshot = desktop.index(sources -> bindRemoteProjects(codex, sources, primary));
                    projects = new ArrayList<>(snapshot.projects());
                    pinnedProjectIds.addAll(snapshot.pinnedProjectIds());
                    saved.stream().filter(p -> !p.runtimeId().equals(codex.primaryRuntimeId())).forEach(projects::add);
                    snapshot.sessions().forEach(row -> rows.put(row.id().toString(), row.withRuntime(primaryRuntime)));
                    activeThreads = new HashSet<>(snapshot.activeThreads());
                }
                if (options != null) {
                    if (activeThreads == null) activeThreads = new HashSet<>();
                    for (var option : desktopOptions) {
                        if (option.id().equals(codex.primaryRuntimeId())) continue;
                        var imports = projects.stream().filter(p -> option.id().equals(p.runtimeId())
                                && p.codexProjectId() != null).toList();
                        if (imports.isEmpty()) continue;
                        var snapshot = codex.desktopHistory(option.id()).index(sources -> imports);
                        pinnedProjectIds.addAll(snapshot.pinnedProjectIds());
                        activeThreads.addAll(snapshot.activeThreads());
                        for (var row : snapshot.sessions()) {
                            if (row.projectId() == null) continue;
                            // Other runtimes use the project-scoped history route, never the primary thread route.
                            rows.putIfAbsent(row.id().toString(), row.inProject(option.id()));
                        }
                    }
                }
            } else if (options == null || primaryRuntime != null) {
                var imported = projects.stream().filter(p -> p.codexProjectId() != null).toList();
                pinnedProjectIds.addAll(desktop.localPinnedProjects(imported));
                var projectRuntimes = new HashMap<UUID, UUID>();
                for (var project : imported) projectRuntimes.put(project.id(), project.runtimeId());
                for (var row : imported.isEmpty() ? desktop.list() : desktop.list(imported)) {
                    var bound = projectRuntimes.get(row.projectId());
                    rows.put(row.id().toString(), bound == null ? row.withRuntime(primaryRuntime) : row.inProject(bound));
                }
                activeThreads = desktop.activeThreads();
            }
        }
        if (options != null && sharesDesktop(owner)) deepSeek.refresh(options, projects, runtimes, runtime, rows);
        mergeLocalSessions(owner, activeThreads, rows, hasBindings() ? runtimes.authorized(enterprise, owner.subject()) : null);
        String defaultWorkspace = ready ? workspace.toString() : "";
        if (options != null) defaultWorkspace = options.size() == 1 ? options.getFirst().workspace() : "";
        return new Index(ready, ready && writable, defaultWorkspace,
                rows.values().stream().sorted(Comparator.comparing(Summary::updatedAt).reversed()).toList(), models, ready ? policies(owner) : List.of(),
                options, hasDesktop && (!remoteProfile() || sharesDesktop(owner)), projects, hasDesktop && sharesDesktop(owner),
                hasDesktop && sharesDesktop(owner), pinnedProjectIds, Map.copyOf(runtimeModels));
    }

    boolean remoteProfile() {
        return runtime instanceof CodexAppServerRuntime codex && codex.remote();
    }

    ProjectFiles.ProjectRef fileReference(Owner owner, ExecutionProjects.Project project) {
        ProjectFiles.CodexSource source = null;
        if (sharesDesktop(owner) && project.codexProjectId() != null
                && runtime instanceof CodexAppServerRuntime codex && codex.includesProject(project)) {
            source = ProjectFiles.CodexSource.forDirectory(project.codexProjectId(), project.localDirectory(), writable);
        }
        var workspace = remoteProfile() && (project.codexProjectId() == null || sharesDesktop(owner))
                ? new ProjectFiles.Workspace(project.localDirectory(), writable, project.codexProjectId()) : null;
        return new ProjectFiles.ProjectRef(owner.tenantId(), project.runtimeId(), project.id(), source, workspace);
    }

    List<ExecutionProjects.Project> projects(Owner owner, List<ExecutionProjects.Project> saved) {
        if (runtime instanceof CodexAppServerRuntime codex && codex.remote() && sharesDesktop(owner)
                && (!hasBindings() || resolvePrimaryRuntime(runtimes.choices(enterprise, owner.subject())) != null)
                && codex.desktopAvailable()) {
            return bindRemoteProjects(codex, desktop.projects(), saved);
        }
        return saved;
    }

    private static List<ExecutionProjects.Project> bindRemoteProjects(CodexAppServerRuntime codex,
            List<CodexDesktopHistory.Source> sources, List<ExecutionProjects.Project> saved) {
        var merged = new ArrayList<>(saved);
        for (var source : codex.remoteProjects(sources)) {
            if (saved.stream().noneMatch(p -> source.id().equals(p.id()) || source.codexProjectId().equals(p.codexProjectId())
                    && source.runtimeId().equals(p.runtimeId())))
                merged.add(source);
        }
        return List.copyOf(merged);
    }

    record RuntimeConcurrency(UUID runtimeId, int currentConcurrency, int maxConcurrency) {}

    List<RuntimeConcurrency> concurrency(Owner owner) {
        if (!enterprise.equals(owner.tenantId()) || !(runtime instanceof CodexAppServerRuntime codex)) return List.of();
        if (!hasBindings()) return List.of(new RuntimeConcurrency(null, codex.currentConcurrency(null, workspace), 1));
        return runtimes.choices(enterprise, owner.subject()).stream()
                .map(option -> new RuntimeConcurrency(option.id(), option.provider() == Provider.CODEX_APP_SERVER
                        ? codex.currentConcurrency(option.id(), workspace) : runtimes.executor(option.id(), option.provider(), runtime).concurrency(),
                        option.maxConcurrency())).toList();
    }

    private boolean hasBindings() {
        return runtimes != null && runtimes.configured();
    }

    private UUID primaryId() {
        return remoteProfile() ? ((CodexAppServerRuntime) runtime).primaryRuntimeId() : null;
    }

    private UUID resolvePrimaryRuntime(List<ExecutionRuntimeDirectory.Option> options) {
        if (options == null) return null;
        UUID primary = primaryId();
        return options.stream().filter(option -> option.capabilities().desktopHistory()).filter(option -> primary == null
                ? workspace.toString().equals(option.workspace()) : primary.equals(option.id()))
                .map(ExecutionRuntimeDirectory.Option::id).findFirst().orElse(null);
    }

    private boolean allowed(Set<UUID> grants, UUID runtimeId) {
        if (grants == null) return true;
        UUID id = runtimeId == null ? primaryId() : runtimeId;
        return id == null ? !grants.isEmpty() : grants.contains(id);
    }

    private void requireRuntime(Owner owner, UUID runtimeId) {
        if (hasBindings() && !allowed(runtimes.authorized(owner.tenantId(), owner.subject()), runtimeId))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "未获该运行时的使用授权");
    }

    RateLimits rateLimits(Owner owner, UUID runtimeId) {
        if (runtime == null || !enterprise.equals(owner.tenantId()))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "运行时当前不可用");
        try {
            var executor = runtime;
            if (hasBindings()) {
                if (runtimeId == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择运行时");
                requireRuntime(owner, runtimeId);
                var option = runtimes.choices(enterprise, owner.subject()).stream()
                        .filter(r -> r.id().equals(runtimeId)).findFirst()
                        .orElseThrow(() -> executionConflict(SampleTransportReturnCode.AGENT_RUNTIME_OFFLINE, "运行时当前不可用"));
                executor = runtimes.executor(runtimeId, option.provider(), runtime);
            } else if (runtimeId != null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "运行时当前不可用");
            }
            var result = executor.rateLimits(runtimeId);
            requireRuntime(owner, runtimeId);
            // A shared runtime grants use of its windows, not the owner's billing information.
            return sharesDesktop(owner) ? result : new RateLimits(null, result.windows(), null, false, null);
        } catch (IOException | IllegalArgumentException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "暂时无法读取运行时限额");
        }
    }

    ModelCatalog nativeModels(Owner owner, UUID runtimeId) {
        if (!hasBindings() || !enterprise.equals(owner.tenantId())) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        requireRuntime(owner, runtimeId);
        var option = runtimes.choices(enterprise, owner.subject()).stream()
                .filter(r -> r.id().equals(runtimeId) && !r.capabilities().desktopHistory())
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "运行时当前不可用"));
        var catalog = runtimes.executor(runtimeId, option.provider(), runtime).models();
        requireRuntime(owner, runtimeId);
        return catalog;
    }

    private List<PermissionPolicy> policies(Owner owner) {
        if (!writable) return List.of(PermissionPolicy.ASK);
        return sharesDesktop(owner) && (!remoteProfile() || remoteFullAccess) ? List.of(PermissionPolicy.values())
                : List.of(PermissionPolicy.ASK, PermissionPolicy.AUTO_REVIEW);
    }

    CodexDesktopHistory desktopHistory(Owner owner) {
        return desktopHistory(owner, null);
    }

    CodexDesktopHistory desktopHistory(Owner owner, UUID runtimeId) {
        return desktopSource(owner, runtimeId).history();
    }

    // Keep the authorized source with the history even when the browser omits runtimeId on resume.
    private record DesktopSource(UUID runtimeId, CodexDesktopHistory history) {}

    private DesktopSource desktopSource(Owner owner, UUID runtimeId) {
        if (!sharesDesktop(owner)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前账号未绑定本机 Codex");
        requireRuntime(owner, runtimeId);
        if (runtimeId == null) {
            if (!hasBindings()) return new DesktopSource(null, desktop);
            UUID primary = resolvePrimaryRuntime(runtimes.choices(enterprise, owner.subject()));
            if (primary == null)
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "未获默认运行时的使用授权");
            runtimeId = primary;
        } else if (!hasBindings() || !desktopRuntime(owner, runtimeId))
            throw executionConflict(SampleTransportReturnCode.AGENT_RUNTIME_OFFLINE, "项目运行时当前不可用");
        var history = runtime instanceof CodexAppServerRuntime codex && codex.remote()
                && !runtimeId.equals(codex.primaryRuntimeId()) ? codex.desktopHistory(runtimeId) : desktop;
        if (projectStore != null) {
            var id = runtimeId;
            history = history.withProjects(sources -> {
                var saved = projectStore.list(owner).stream().filter(p -> id.equals(p.runtimeId())).toList();
                return runtime instanceof CodexAppServerRuntime codex && codex.remote() && id.equals(codex.primaryRuntimeId())
                        ? bindRemoteProjects(codex, sources, saved) : saved;
            });
        }
        return new DesktopSource(runtimeId, history);
    }

    private boolean desktopRuntime(Owner owner, UUID id) {
        return runtimes.choices(enterprise, owner.subject()).stream()
                .anyMatch(option -> id.equals(option.id()) && option.capabilities().desktopHistory());
    }

    private boolean sharesDesktop(Owner owner) {
        return desktop != null && enterprise.equals(owner.tenantId()) && !desktopOwner.isBlank()
                && desktopOwner.equals(owner.subject());
    }

    private synchronized void mergeLocalSessions(Owner owner, Set<String> activeDesktopThreads, Map<String, Summary> rows, Set<UUID> grants) {
        expire();
        var localRows = new LinkedHashMap<String, Summary>();
        var preferred = BinaryOperator.maxBy(Comparator.comparing(Summary::serverRunning).thenComparing(Summary::updatedAt));
        for (var chat : chats.values()) {
            if (!chat.owner.equals(owner) || !allowed(grants, chat.runtimeId)) continue;
            // Codex assigns its own thread ID after Summer has already exposed the chat ID.
            String threadId = chat.provider == Provider.DEEPSEEK_HARNESS && chat.session != null
                    ? DeepSeekHistory.id(chat.runtimeId, chat.session.id()).toString()
                    : !chat.desktopCapable() ? chat.runtimeId + ":" + chat.id
                    : chat.session == null ? chat.id.toString() : chat.session.id();
            localRows.merge(threadId, chat.summary(activeDesktopThreads), preferred);
        }
        localRows.forEach((threadId, local) -> rows.merge(threadId, local, AgentExecutionSessions::mergeSummary));
    }

    private static Summary mergeSummary(Summary recorded, Summary web) {
        var updated = recorded.updatedAt().isAfter(web.updatedAt()) ? recorded.updatedAt() : web.updatedAt();
        return new Summary(web.id(), recorded.title(), updated, web.workspace(), web.runtimeId(),
                web.projectId() != null ? web.projectId() : recorded.projectId(), web.readOnly(),
                web.serverRunning() ? Boolean.FALSE : recorded.desktopRunning(), web.serverRunning(),
                !web.serverRunning() && recorded.writerBusy(), recorded.readState() != null ? recorded.readState() : web.readState());
    }

    void markRead(Owner owner, UUID chatId, ExecutionProjects.Project project, String expectedRevision) {
        UUID threadId = chatId;
        UUID runtimeId = project == null ? null : project.runtimeId();
        if (project != null && project.codexProjectId() == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        synchronized (this) {
            if (project == null && chats.containsKey(chatId)) {
                var chat = owned(owner, chatId);
                var turn = chat.last();
                if (turn.running()) throw readConflict();
                if (expectedRevision.startsWith("summer:")) {
                    if (!"SUCCEEDED".equals(turn.status) || !expectedRevision.equals("summer:" + turn.id)) throw readConflict();
                    turn.read = true;
                    listeners.forEach(l -> l.changed(owner, chatId, true));
                    return;
                }
                threadId = recordedThread(chat);
                runtimeId = chat.runtimeId;
            }
        }
        if (threadId == null || !sharesDesktop(owner)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        desktopHistory(owner, runtimeId).markRead(threadId, project, expectedRevision);
        listeners.forEach(l -> l.changed(owner, chatId, true));
    }

    static ResponseStatusException readConflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "会话已更新，请重新查看");
    }

    record ChatProject(UUID id, boolean mappedDirectory) {}

    synchronized ChatProject chatProject(Owner owner, UUID chatId) {
        var chat = chats.get(chatId);
        if (chat == null && sharesDesktop(owner)) {
            var source = deepSeek.find(chatId);
            if (source != null && source.summary().projectId() != null)
                return new ChatProject(source.summary().projectId(), true);
        }
        return chat != null && chat.owner.equals(owner) && chat.projectId != null
                ? new ChatProject(chat.projectId, chat.mappedDirectory) : null;
    }

    synchronized void requireIdleProject(Owner owner, UUID projectId) {
        if (chats.values().stream().anyMatch(chat -> chat.owner.equals(owner) && projectId.equals(chat.projectId)
                && chat.last().running()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "项目中有正在执行的会话，请先等待完成或停止执行");
    }

    private record BranchRequest(Owner owner, UUID chatId, UUID requestId) {}
    private final Cache<BranchRequest, Summary> branches = Caffeine.newBuilder()
            .maximumSize(512).expireAfterWrite(Duration.ofMinutes(30)).build();

    Summary createBranch(Owner owner, UUID chatId, UUID requestId) {
        if (!sharesDesktop(owner)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        synchronized (this) {
            if (chats.containsKey(chatId)) owned(owner, chatId);
            else requireRuntime(owner, null);
        }
        return branches.get(new BranchRequest(owner, chatId, requestId), key -> {
            UUID threadId = chatId;
            UUID runtimeId = null;
            synchronized (this) {
                expire();
                if (chats.containsKey(chatId)) {
                    var chat = owned(owner, chatId);
                    threadId = recordedThread(chat);
                    runtimeId = chat.runtimeId;
                    if (threadId == null || chat.last().running())
                        throw executionConflict(SampleTransportReturnCode.AGENT_EXECUTION_BUSY, "请在本轮执行结束后创建聊天分支");
                }
            }
            // The web chat id can differ from the provider id. Never accept either a path
            // or a runtime override from the branch request.
            var source = desktopSource(owner, runtimeId);
            return source.history().createBranch(threadId).withRuntime(source.runtimeId());
        });
    }

    private synchronized DeepSeekHistory.Source nativeSource(Owner owner, UUID chatId) {
        if (!sharesDesktop(owner)) return null;
        var chat = chats.get(chatId);
        if (chat == null) return deepSeek.find(chatId);
        if (chat.provider != Provider.DEEPSEEK_HARNESS || !chat.owner.equals(owner)
                || chat.session == null || chat.last().running()) return null;
        return deepSeek.find(DeepSeekHistory.id(chat.runtimeId, chat.session.id()));
    }

    private Detail nativeDetail(Owner owner, DeepSeekHistory.Source source) {
        var id = source.summary().runtimeId();
        requireRuntime(owner, id);
        var detail = deepSeek.read(source, runtimes, runtime);
        requireRuntime(owner, id);
        return detail;
    }

    Detail detail(Owner owner, UUID chatId) { return detail(owner, chatId, null); }

    Detail detail(Owner owner, UUID chatId, UUID stepsTurnId) {
        return detail(owner, chatId, stepsTurnId, null);
    }

    Detail detail(Owner owner, UUID chatId, UUID stepsTurnId, String commandStepId) {
        var nativeSource = nativeSource(owner, chatId);
        if (nativeSource != null) {
            var saved = nativeDetail(owner, nativeSource);
            synchronized (this) {
                if (!chats.containsKey(chatId)) return saved;
                var current = owned(owner, chatId);
                if (current.last().running()) return current.detail();
                return current.mergeRecorded(saved);
            }
        }
        Detail remembered = null;
        UUID threadId = chatId;
        String desktopSession = null;
        synchronized (this) {
            expire();
            if (chats.containsKey(chatId)) {
                var current = owned(owner, chatId);
                remembered = current.detail();
                if (!current.desktopCapable() || !sharesDesktop(owner) || current.session == null || current.last().running()
                        && (stepsTurnId == null || current.last().id.equals(stepsTurnId))) return remembered;
                desktopSession = current.session.id();
                threadId = recordedThread(current);
            }
        }
        if (!sharesDesktop(owner)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var source = desktopSource(owner, remembered == null ? null : remembered.session().runtimeId());
        var detail = threadId == null ? null : readRecorded(source, threadId, stepsTurnId, remembered != null, commandStepId);
        if (detail == null) {
            if (remembered == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            try {
                var summary = remembered.session().withDesktopRunning(source.history().activeThreads().contains(desktopSession));
                return new Detail(summary, remembered.turns(), remembered.permissionPolicy(), remembered.contextUsage());
            } catch (ResponseStatusException unavailable) {
                if (unavailable.getStatusCode() != HttpStatus.SERVICE_UNAVAILABLE) throw unavailable;
                return remembered;
            }
        }
        synchronized (this) {
            var chat = chats.get(chatId);
            if (chat == null) return detail;
            var current = owned(owner, chatId);
            if (current.last().running()) {
                var live = current.detail();
                if (stepsTurnId == null) return live;
                var expanded = detail.turns().stream().filter(t -> t.id().equals(stepsTurnId)).findFirst();
                return new Detail(live.session(), live.turns().stream()
                        .map(t -> t.id().equals(stepsTurnId) && t.isStepsDeferred() ? expanded.orElse(t) : t).toList(),
                        live.permissionPolicy(), live.contextUsage());
            }
            current.reconcileUnknown(detail);
            return current.mergeRecorded(detail);
        }
    }

    record TurnUpdate(long revision, Turn turn, ContextUsage contextUsage, Long idleSeconds) {}

    // A single latch wakes all viewers of this turn. Never wait under the sessions lock.
    TurnUpdate awaitUpdate(Owner owner, UUID chatId, UUID runId, long revision) throws InterruptedException {
        CountDownLatch changed;
        synchronized (this) {
            var chat = owned(owner, chatId);
            var turn = chat.last();
            if (!turn.id.equals(runId) || !turn.running() || turn.revision != revision)
                return chat.update(runId, revision);
            if (turn.waiters == null) turn.waiters = new CountDownLatch(1);
            changed = turn.waiters;
        }
        changed.await(1, TimeUnit.SECONDS);
        synchronized (this) {
            return owned(owner, chatId).update(runId, revision);
        }
    }

    private static UUID recordedThread(Chat chat) {
        if (!chat.desktopCapable() || chat.session == null) return null;
        try {
            return UUID.fromString(chat.session.id());
        } catch (IllegalArgumentException notRecorded) {
            return null;
        }
    }

    private Detail readRecorded(DesktopSource source, UUID threadId, UUID stepsTurnId, boolean hasWebHistory, String commandStepId) {
        try {
            var history = source.history();
            var detail = stepsTurnId == null ? history.read(threadId)
                    : commandStepId == null ? history.read(threadId, null, stepsTurnId)
                    : history.read(threadId, null, stepsTurnId, commandStepId);
            if (detail == null || source.runtimeId() == null) return detail;
            return new Detail(detail.session().withRuntime(source.runtimeId()), detail.turns(),
                    detail.permissionPolicy(), detail.contextUsage(), detail.liveRevision());
        } catch (ResponseStatusException failure) {
            if (!hasWebHistory || failure.getStatusCode() != HttpStatus.NOT_FOUND
                    && failure.getStatusCode() != HttpStatus.SERVICE_UNAVAILABLE) throw failure;
            return null;
        }
    }

    GeneratedImage image(Owner owner, UUID chatId, UUID runId, String imageId) {
        var source = outputSource(owner, chatId, runId, GeneratedImage.isScreenshot(imageId) ? null : imageId);
        return source.history().image(source.thread(), null, source.turn(), imageId);
    }

    void file(Owner owner, UUID chatId, UUID runId, String fileId, TurnOutput.Destination destination) {
        if (fileId.startsWith("upload-")) {
            TurnAttachments batch;
            synchronized (this) {
                expire();
                batch = owned(owner, chatId).turns.stream()
                        .filter(t -> t.id.equals(runId) || runId.toString().equals(t.sourceTurnId))
                        .findFirst().orElseThrow(TurnOutput::attachmentMissing).attachments;
            }
            batch.download(fileId, destination);
            return;
        }
        if (fileId.startsWith("input-") && !sharesDesktop(owner)) throw TurnOutput.attachmentMissing();
        var source = outputSource(owner, chatId, runId, null);
        source.history().file(source.thread(), null, source.turn(), fileId, destination);
    }

    private record OutputSource(CodexDesktopHistory history, UUID thread, UUID turn) {}

    private OutputSource outputSource(Owner owner, UUID chatId, UUID runId, String generatedImageId) {
        UUID thread = chatId;
        UUID turn = runId;
        UUID runtimeId = null;
        synchronized (this) {
            expire();
            var chat = chats.get(chatId);
            if (chat != null) {
                owned(owner, chatId);
                thread = recordedThread(chat);
                runtimeId = chat.runtimeId;
                if (thread == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
                // Summer assigns IDs before Codex binds its own thread and turn.
                var web = chat.turns.stream().filter(t -> t.id.equals(runId)
                        || runId.toString().equals(t.sourceTurnId)).findFirst().orElse(null);
                if (web != null) {
                    if (web.running() || web.sourceTurnId == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
                    turn = UUID.fromString(web.sourceTurnId);
                }
                if (!sharesDesktop(owner) && generatedImageId == null) {
                    if (web == null || !"SUCCEEDED".equals(web.status))
                        throw new ResponseStatusException(HttpStatus.NOT_FOUND);
                } else if (!sharesDesktop(owner)) {
                    var step = web == null ? null : web.steps.get(generatedImageId);
                    if (step == null || !"image".equals(step.kind()) || step.state() != StepState.SUCCEEDED)
                        throw new ResponseStatusException(HttpStatus.NOT_FOUND);
                }
            } else if (!sharesDesktop(owner)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        // Never wait for a runtime under the sessions lock.
        var history = sharesDesktop(owner) ? desktopHistory(owner, runtimeId)
                : runtime instanceof CodexAppServerRuntime codex && codex.remote() ? codex.desktopHistory(runtimeId) : desktop;
        if (history == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return new OutputSource(history, thread, turn);
    }

    Suggestion suggestion(Owner owner, UUID chatId, UUID runId) {
        SourceTurn source = suggestionSource(owner, chatId, runId);
        return new Suggestion(source == null ? null : runtime.suggestNextMessage(source).orElse(null));
    }

    private SourceTurn suggestionSource(Owner owner, UUID chatId, UUID runId) {
        UUID threadId = chatId;
        synchronized (this) {
            expire();
            if (chats.containsKey(chatId)) {
                var chat = owned(owner, chatId);
                if (!chat.desktopCapable()) return null;
                var turn = chat.last();
                threadId = recordedThread(chat);
                boolean lastWebTurn = turn.id.equals(runId) || runId.toString().equals(turn.sourceTurnId);
                if (threadId == null || turn.running() || lastWebTurn) {
                    if (!lastWebTurn || !"SUCCEEDED".equals(turn.status)
                            || chat.session == null || turn.sourceTurnId == null) return null;
                    if (sharesDesktop(owner) && desktopHistory(owner, chat.runtimeId).activeThreads().contains(chat.session.id())) return null;
                    return new SourceTurn(chat.session, turn.sourceTurnId, chat.runtimeId);
                }
            }
        }
        if (!sharesDesktop(owner)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var detail = desktopHistory(owner).read(threadId);
        if (detail.session().writerBusy() || Boolean.TRUE.equals(detail.session().desktopRunning())) return null;
        var turns = detail.turns();
        if (turns.isEmpty()) return null;
        var last = turns.getLast();
        return last.id().equals(runId) && "SUCCEEDED".equals(last.status())
                ? new SourceTurn(new SessionRef(runtime.provider(), threadId.toString()), runId.toString()) : null;
    }

    Detail submit(Owner owner, UUID chatId, UUID runId, String prompt, String model, String effort) {
        return submit(owner, chatId, runId, prompt, model, effort, PermissionPolicy.ASK, TurnAttachments.EMPTY);
    }

    Detail submit(Owner owner, UUID chatId, UUID runId, String prompt, String model, String effort, PermissionPolicy policy, TurnAttachments attachments) {
        return submit(owner, chatId, runId, prompt, model, effort, policy, attachments, null);
    }

    Detail submit(Owner owner, UUID chatId, UUID runId, String prompt, String model, String effort,
                  PermissionPolicy policy, TurnAttachments attachments, UUID selectedRuntime) {
        return submit(owner, chatId, runId, prompt, model, effort, policy, attachments, selectedRuntime, null);
    }

    Detail submit(Owner owner, UUID chatId, UUID runId, String prompt, String model, String effort,
                  PermissionPolicy policy, TurnAttachments attachments, UUID selectedRuntime, String serviceTier) {
        return submit(owner, chatId, runId, prompt, model, effort, policy, attachments, selectedRuntime, serviceTier, null);
    }

    Detail submit(Owner owner, UUID chatId, UUID runId, String prompt, String model, String effort,
                  PermissionPolicy policy, TurnAttachments attachments, UUID selectedRuntime, String serviceTier,
                  ExecutionProjects.Project project) {
        return submit(owner, chatId, runId, prompt, model, effort, policy, attachments, selectedRuntime, serviceTier, project, null);
    }

    Detail submit(Owner owner, UUID chatId, UUID runId, String prompt, String model, String effort,
                  PermissionPolicy policy, TurnAttachments attachments, UUID selectedRuntime, String serviceTier,
                  ExecutionProjects.Project project, AgentTaskNotifications.Delivery onSuccess) {
        if (policy == null) policy = PermissionPolicy.ASK;
        if (!policies(owner).contains(policy))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前账号或工作区未启用此权限策略");
        if (remoteProfile() && attachments.files.stream().anyMatch(file -> !file.image()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "远程执行的附件仅支持 PNG、JPEG、GIF 和 WebP 图片");
        UUID threadId = chatId;
        var nativeSource = nativeSource(owner, chatId);
        if (nativeSource != null) {
            var detail = nativeDetail(owner, nativeSource);
            if (detail.session().writerBusy())
                throw executionConflict(SampleTransportReturnCode.AGENT_EXECUTION_BUSY, "DeepSeek 客户端正在占用会话，请在客户端释放后再发送");
            if (selectedRuntime != null && !selectedRuntime.equals(detail.session().runtimeId()))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "此会话已绑定其他运行时");
            if (project != null && (!project.id().equals(detail.session().projectId())
                    || !project.localDirectory().equals(detail.session().workspace())
                    || !project.runtimeId().equals(detail.session().runtimeId())))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "项目的目录映射已变更，请刷新会话");
            return start(owner, chatId, runId, prompt, model, effort, policy, detail, attachments,
                    detail.session().runtimeId(), serviceTier, project, onSuccess, nativeSource.nativeId());
        }
        boolean hasWebHistory;
        UUID historyRuntime;
        synchronized (this) {
            var chat = chats.get(chatId);
            hasWebHistory = chat != null;
            historyRuntime = chat == null ? null : chat.runtimeId;
            if (chat != null) threadId = recordedThread(owned(owner, chatId));
            if (chatId.equals(runId) || !sharesDesktop(owner) || threadId == null
                    || chat != null && (chat.last().running() || chat.turns.stream().anyMatch(t -> t.id.equals(runId))))
                return start(owner, chatId, runId, prompt, model, effort, policy, null, attachments, selectedRuntime, serviceTier, project, onSuccess, null);
        }
        Detail imported;
        if (!hasWebHistory && project != null && project.codexProjectId() != null) {
            var source = desktopSource(owner, project.runtimeId());
            var detail = source.history().read(threadId, project);
            imported = new Detail(detail.session().withRuntime(source.runtimeId()), detail.turns(),
                    detail.permissionPolicy(), detail.contextUsage(), detail.liveRevision());
        } else {
            imported = readRecorded(desktopSource(owner, historyRuntime), threadId, null, hasWebHistory, null);
            if (!hasWebHistory && imported != null && imported.session().projectId() != null && projectStore != null)
                project = resumeProject(owner, imported.session());
        }
        return start(owner, chatId, runId, prompt, model, effort, policy, imported, attachments, selectedRuntime, serviceTier, project, onSuccess, null);
    }

    // An ID-only desktop resume needs the same project grant as a new project chat.
    // A manual directory or a different runtime cannot replace it while history is loading.
    private ExecutionProjects.Project resumeProject(Owner owner, Summary thread) {
        return projects(owner, projectStore.list(owner)).stream()
                .filter(p -> thread.projectId().equals(p.id()) && p.runtimeId().equals(thread.runtimeId())
                        && p.codexProjectId() != null)
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "找不到此会话原来绑定的 Codex 项目，请刷新项目列表")).requireActive();
    }

    private synchronized Detail start(Owner owner, UUID chatId, UUID runId, String prompt, String model,
                                      String effort, PermissionPolicy policy, Detail imported, TurnAttachments attachments, UUID selectedRuntime, String serviceTier, ExecutionProjects.Project project, AgentTaskNotifications.Delivery onSuccess, String nativeId) {
        if (runtime == null || !enterprise.equals(owner.tenantId()))
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "当前企业尚未配置执行工作区");
        expire();
        boolean first = !chats.containsKey(chatId) && (chatId.equals(runId) || imported != null);
        if (first && chats.size() >= 64) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "会话数量已达上限");
        Chat chat = first ? newChat(owner, chatId, prompt, imported, project == null ? selectedRuntime : project.runtimeId(), project) : owned(owner, chatId);
        if (first && nativeId != null) {
            chat.provider = Provider.DEEPSEEK_HARNESS;
            chat.session = new SessionRef(chat.provider, nativeId);
        }
        if (project != null && !project.id().equals(chat.projectId))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "此会话已绑定其他项目或工作区");
        if (selectedRuntime != null && !selectedRuntime.equals(chat.runtimeId))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "此会话已绑定其他运行时");
        for (var previous : chat.turns) {
            if (previous.id.equals(runId)) {
                if (previous.prompt.equals(prompt) && Objects.equals(previous.model, model)
                        && previous.policy == policy && Objects.equals(previous.effort, effort)
                        && Objects.equals(previous.serviceTier, serviceTier) && previous.attachments.sameContent(attachments)) return chat.detail();
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该执行标识已使用");
            }
        }
        int maxConcurrency = chat.runtimeId == null ? 1 : runtimes.maxConcurrency(enterprise, owner.subject(), chat.runtimeId)
                .orElseThrow(() -> executionConflict(SampleTransportReturnCode.AGENT_RUNTIME_OFFLINE, "会话绑定的运行时当前不可用"));
        if (!first && imported != null) chat.reconcileUnknown(imported);
        if (!first && (chat.last().running() || chat.last().status.equals("UNKNOWN")
                || chat.session == null && !chat.last().openRejected))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前会话无法续接");
        if (chat.turns.size() >= 32) throw new ResponseStatusException(HttpStatus.CONFLICT, "请新建会话继续");
        CodexDesktopHistory.Source desktopProject = null;
        if (chat.projectId != null) {
            var option = runtimes.choices(enterprise, owner.subject()).stream().filter(r -> r.id().equals(chat.runtimeId))
                    .findFirst().orElseThrow(() -> executionConflict(SampleTransportReturnCode.AGENT_RUNTIME_OFFLINE, "项目运行时当前不可用"));
            if (chat.mappedDirectory) {
                if (project == null || !option.id().equals(project.runtimeId()))
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "项目的目录映射已变更，请重新打开项目");
                desktopProject = desktopHistory(owner, chat.runtimeId).projects().stream()
                        .filter(source -> source.id().equals(project.codexProjectId()) && source.roots().contains(project.localDirectory())
                                && source.roots().contains(chat.workspace.toString()))
                        .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "本机 Codex 已移除该项目或目录，请更新项目映射"));
            } else if (!remoteProfile()) {
                ExecutionProjects.directory(option, chat.workspace.toString());
            }
        }
        // A new Summer chat opens a fresh Codex thread. Check occupancy only when resuming an existing thread.
        String resumedThread = chat.session != null ? chat.session.id() : imported != null ? chatId.toString() : null;
        if (chat.desktopCapable() && sharesDesktop(owner) && resumedThread != null
                && ((imported != null && Boolean.TRUE.equals(imported.session().desktopRunning()))
                    || desktopHistory(owner, chat.runtimeId).activeThreads().contains(resumedThread)))
            throw executionConflict(SampleTransportReturnCode.AGENT_EXECUTION_BUSY, "客户端执行中，请等待本轮结束");
        if (imported != null && imported.session().writerBusy())
            throw executionConflict(SampleTransportReturnCode.AGENT_EXECUTION_BUSY, "另一个 Codex 连接占用了此会话。请在原连接中继续，或等它释放会话后再发送。");
        if (imported != null) {
            chat.title = imported.session().title();
            chat.history = imported.turns();
            chat.contextUsage = chat.latestUsage(imported);
            if (first && nativeId == null) chat.session = new SessionRef(runtime.provider(), imported.session().id().toString());
        }
        if (!chat.desktopCapable()) {
            var capabilities = chat.provider.capabilities();
            if (!capabilities.permissionPolicies().contains(policy))
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "此运行时不支持所选权限策略");
            if (!capabilities.imageInput() && !attachments.files.isEmpty())
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "此运行时暂不支持附件");
            if (serviceTier != null || model == null && effort != null || !capabilities.modelSelection() && model != null)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "此运行时不支持所选模型参数");
        } else if ((model != null || effort != null || serviceTier != null) && runtime instanceof CodexAppServerRuntime codex) {
            var catalog = codex.remote() && chat.runtimeId != null ? codex.models(chat.runtimeId) : codex.models();
            if (!catalog.accepts(model, effort, serviceTier))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "当前运行时不支持所选模型、推理强度或服务等级，请刷新后重新选择");
        }
        var turn = new RunningTurn(runId, prompt, model, effort, policy, serviceTier,
                chat.history == null ? 0 : chat.history.size());
        turn.onSuccess = onSuccess;
        turn.attachments = attachments;
        var message = new StringBuilder(prompt);
        for (var file : attachments.files) {
            message.append("\n📎 ").append(file.name());
            if (!file.image()) message.append("（本地附件路径 ").append(file.path()).append("）");
        }
        var request = new RunRequest(turn.runtimeId, chat.workspace, "web", message.toString(), Optional.ofNullable(chat.session),
                Duration.ofMinutes(10), model, effort, attachments.files.stream().filter(TurnAttachments.File::image)
                        .map(TurnAttachments.File::path).toList(), policy, serviceTier);
        CompletionStage<RunResult> result;
        try {
            turn.executor = chat.provider == Provider.CODEX_APP_SERVER
                    ? runtime : runtimes.executor(chat.runtimeId, chat.provider, runtime);
            java.util.function.Consumer<RunEvent> sink = update -> event(chat, turn, update.payload());
            var source = desktopProject == null ? null
                    : new ProjectSource(desktopProject.id(), desktopProject.name(), desktopProject.roots());
            result = chat.runtimeId == null ? turn.executor.execute(request, sink)
                    : turn.executor.execute(request, sink, new Target(chat.runtimeId, maxConcurrency, writable, source));
        } catch (java.util.concurrent.RejectedExecutionException capacity) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "运行时已达到最大并发数，请稍后重试");
        } catch (CodexAppServerRuntime.WorkspaceUnavailable unavailable) {
            throw executionConflict(SampleTransportReturnCode.AGENT_EXECUTION_CONFLICT,
                    "运行时无法使用此会话的工作目录，请检查项目目录和运行时授权");
        } catch (CodexAppServerRuntime.ExecutionBusy busy) {
            throw executionConflict(SampleTransportReturnCode.AGENT_EXECUTION_BUSY, "会话或工作区正在执行，请等待本轮结束");
        } catch (IllegalArgumentException unavailable) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "运行时无法启动本轮执行，请刷新会话后重试");
        }
        if (attachments != TurnAttachments.EMPTY) attachments.retained = true;
        chat.turns.add(turn);
        chat.updated = turn.started;
        chats.put(chatId, chat);
        listeners.forEach(l -> l.changed(owner, chatId, true));
        result.whenComplete((finished, problem) -> finish(chat, turn, finished, problem));
        return chat.detail();
    }

    private Chat newChat(Owner owner, UUID chatId, String prompt, Detail imported, UUID selectedRuntime, ExecutionProjects.Project project) {
        if (hasBindings()) {
            if (selectedRuntime != null || imported != null) requireRuntime(owner, selectedRuntime);
            else if (runtimes.authorized(enterprise, owner.subject()).isEmpty())
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "未获运行时使用授权");
            if (imported != null) {
                UUID sourceRuntime = imported.session().runtimeId();
                if (sourceRuntime == null || selectedRuntime != null && !selectedRuntime.equals(sourceRuntime))
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "此会话已绑定其他运行时");
                return new Chat(owner, chatId, imported.session().title(), sourceRuntime,
                        remoteProfile() || project != null && project.codexProjectId() != null
                                ? Path.of(imported.session().workspace()) : workspace,
                        project == null ? null : project.id(), project != null && project.codexProjectId() != null);
            }
            var options = runtimes.choices(enterprise, owner.subject());
            var selected = options.stream().filter(option -> selectedRuntime == null
                    ? options.size() == 1 : selectedRuntime.equals(option.id())).findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "请选择在线且已上报可用目录的运行时"));
            var root = Path.of(selected.workspace());
            var directory = project == null ? root : Path.of(project.localDirectory());
            boolean mappedDirectory = project != null && project.codexProjectId() != null
                    && (remoteProfile() || !directory.startsWith(root));
            var chat = new Chat(owner, chatId, prompt, selected.id(), directory, project == null ? null : project.id(), mappedDirectory);
            chat.provider = selected.provider();
            return chat;
        }
        if (selectedRuntime != null)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "此会话无法使用所选运行时");
        return new Chat(owner, chatId, imported == null ? prompt : imported.session().title(), null, workspace, null, false);
    }

    CompletionStage<ControlReceipt> stop(Owner owner, UUID chatId, UUID runId) {
        RunningTurn turn = activeTurn(owner, chatId, runId);
        return turn.executor.interrupt(turn.runtimeId);
    }

    CompletionStage<ControlReceipt> approve(Owner owner, UUID chatId, UUID runId, UUID interactionId, boolean allow) {
        RunningTurn turn = activeTurn(owner, chatId, runId);
        return turn.executor.respond(turn.runtimeId, interactionId, allow ? ApprovalDecision.APPROVE_ONCE : ApprovalDecision.DENY);
    }

    private synchronized RunningTurn activeTurn(Owner owner, UUID chatId, UUID runId) {
        RunningTurn turn = owned(owner, chatId).last();
        if (!turn.id.equals(runId) || !turn.running())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该轮执行已结束");
        return turn;
    }

    private Chat owned(Owner owner, UUID id) {
        Chat chat = chats.get(id);
        if (chat == null || !chat.owner.equals(owner)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        requireRuntime(owner, chat.runtimeId);
        return chat;
    }

    private void expire() {
        Instant cutoff = Instant.now().minus(Duration.ofDays(1));
        chats.values().removeIf(chat -> {
            if (chat.last().running() || !chat.updated.isBefore(cutoff)) return false;
            chat.turns.forEach(turn -> turn.attachments.remove());
            return true;
        });
    }

    synchronized void clearAttachments() {
        chats.values().forEach(chat -> chat.turns.forEach(turn -> turn.attachments.remove()));
    }

    private synchronized void event(Chat chat, RunningTurn turn, Event event) {
        if (event instanceof SessionBound bound) chat.session = bound.session();
        if (event instanceof ContextUsage usage) chat.contextUsage = usage;
        if (event instanceof TextDelta part) {
            if (!part.messageId().equals(turn.messageId)) turn.text.setLength(0);
            turn.messageId = part.messageId();
            turn.text.append(part.text(), 0, Math.min(part.text().length(), MAX_TEXT - turn.text.length()));
        }
        if (event instanceof InteractionRequested ask && ask.interaction() instanceof ApprovalRequest approval)
            turn.approvals.put(ask.interactionId(), new Approval(ask.interactionId(), approval.action(), approval.summary()));
        if (event instanceof InteractionClosed closed) turn.approvals.remove(closed.interactionId());
        if (event instanceof StepChanged step) {
            if ((step.kind().equals("commentary") || CodexMessages.conversation(step))
                    && step.stepId().equals(turn.messageId)) turn.text.setLength(0);
            CodexSteps.remember(turn.steps, step);
            turn.step = step.label();
        }
        turn.changed();
        listeners.forEach(l -> l.changed(chat.owner, chat.id, false));
    }

    private synchronized void finish(Chat chat, RunningTurn turn, RunResult result, Throwable problem) {
        turn.approvals.clear();
        turn.ended = Instant.now();
        turn.changed();
        chat.updated = turn.ended;
        listeners.forEach(l -> l.changed(chat.owner, chat.id, true));
        turn.status = problem == null ? result.status().name() : "UNKNOWN";
        if (problem != null) turn.error = "执行结果未知";
        else {
            turn.sourceTurnId = result.sourceTurnId();
            // The bridge rejected thread/start before any prompt reached Codex. Only a new explicit
            // submission may open the thread, with the same ownership and runtime checks as before.
            turn.openRejected = chat.session == null && result.status() == RunStatus.FAILED
                    && result.sourceTurnId() == null
                    && result.failure().map(Failure::code).orElse(null) == FailureCode.THREAD_OPEN_REJECTED;
            result.finalText().filter(s -> !s.isBlank()).ifPresent(s -> {
                turn.text.setLength(0);
                turn.text.append(s, 0, Math.min(s.length(), MAX_TEXT));
            });
            turn.error = result.failure().map(Failure::message).orElse("");
            turn.notifySuccess(chat, chat.title, result.finalText().orElse(""));
        }
    }

    private static final class Chat {
        final Owner owner;
        final UUID id;
        String title;
        final UUID runtimeId;
        final UUID projectId;
        final boolean mappedDirectory;
        final Path workspace;
        final List<RunningTurn> turns = new ArrayList<>();
        Instant updated = Instant.now();
        Provider provider = Provider.CODEX_APP_SERVER;
        boolean desktopCapable() { return provider.capabilities().desktopHistory(); }
        SessionRef session;
        List<Turn> history;
        ContextUsage contextUsage;

        Chat(Owner owner, UUID id, String prompt, UUID runtimeId, Path workspace, UUID projectId, boolean mappedDirectory) {
            this.mappedDirectory = mappedDirectory;
            this.projectId = projectId;
            this.runtimeId = runtimeId;
            this.workspace = workspace;
            this.owner = owner;
            this.id = id;
            String firstLine = prompt.strip().lines().findFirst().orElse("").strip();
            this.title = firstLine.substring(0, firstLine.offsetByCodePoints(0,
                    Math.min(60, firstLine.codePointCount(0, firstLine.length()))));
        }

        RunningTurn last() { return turns.getLast(); }

        void reconcileUnknown(Detail recorded) {
            var turn = last();
            if (!"UNKNOWN".equals(turn.status) || turn.sourceTurnId == null || session == null
                    || !session.id().equals(recorded.session().id().toString())) return;
            // A lost connection can hide the terminal event. Never infer completion from a later turn.
            for (var saved : recorded.turns()) {
                if (!turn.sourceTurnId.equals(saved.id().toString())) continue;
                if (!Set.of("SUCCEEDED", "INTERRUPTED", "FAILED").contains(saved.status())) return;
                turn.status = saved.status();
                turn.error = saved.error();
                turn.text.setLength(0);
                turn.text.append(saved.text(), 0, Math.min(MAX_TEXT, saved.text().length()));
                turn.ended = turn.started.plusSeconds(saved.seconds());
                turn.notifySuccess(this, recorded.session().title(), saved.text());
                turn.changed();
                return;
            }
        }

        Summary summary(Set<String> activeDesktopThreads) {
            boolean serverRunning = last().running();
            Boolean desktopRunning = desktopCapable() && activeDesktopThreads != null && session != null
                    ? !serverRunning && activeDesktopThreads.contains(session.id()) : null;
            var state = "SUCCEEDED".equals(last().status) ? new ReadState(!last().read, "summer:" + last().id) : null;
            return new Summary(id, title, updated, workspace.toString(),
                    runtimeId, projectId, false, desktopRunning, serverRunning, false, state);
        }
        ContextUsage latestUsage(Detail recorded) {
            if (contextUsage == null) return recorded.contextUsage();
            return recorded.contextUsage() != null && recorded.session().updatedAt().isAfter(updated)
                    ? recorded.contextUsage() : contextUsage;
        }

        Detail mergeRecorded(Detail recorded) {
            return new Detail(mergeSummary(recorded.session(), summary(null)), withDesktopTurns(recorded.turns()),
                    last().policy, latestUsage(recorded));
        }

        Detail detail() {
            var views = history == null ? turns.stream().map(RunningTurn::view).toList() : withDesktopTurns(history);
            return new Detail(summary(null), views, last().policy, contextUsage, last().running() ? last().revision : null);
        }

        TurnUpdate update(UUID runId, long previousRevision) {
            var turn = last();
            if (!turn.id.equals(runId)) return new TurnUpdate(turn.revision, null, null, null);
            if (turn.running() && turn.revision == previousRevision)
                return new TurnUpdate(turn.revision, null, null, turn.seconds());
            return new TurnUpdate(turn.revision, turn.view(), contextUsage, null);
        }

        List<Turn> withDesktopTurns(List<Turn> recorded) {
            var combined = new ArrayList<>(recorded);
            int inserted = 0;
            int afterPrevious = 0;
            for (var web : turns) {
                // ACP does not emit a source turn ID. Only match the expected position
                // and prompt, so repeated identical messages remain separate turns.
                if (provider == Provider.DEEPSEEK_HARNESS && web.sourceTurnId == null
                        && web.desktopTurnsAtSubmit < recorded.size()) {
                    var candidate = recorded.get(web.desktopTurnsAtSubmit);
                    if (candidate.prompt().equals(web.prompt)) web.sourceTurnId = candidate.id().toString();
                }
                int index = 0;
                while (index < combined.size() && !combined.get(index).id().toString().equals(web.sourceTurnId)) index++;
                if (index == combined.size()) {
                    // The provider can reject a resume before recording a turn, or publish it after our response.
                    index = Math.max(afterPrevious, Math.min(web.desktopTurnsAtSubmit + inserted, combined.size()));
                    combined.add(index, web.view());
                    inserted++;
                } else {
                    var saved = combined.get(index);
                    var local = web.view(saved.id());
                    if (!web.status.equals(saved.status()) || !web.error.isEmpty() || saved.text().isEmpty() && !web.text.isEmpty()) {
                        combined.set(index, local);
                    } else {
                        combined.set(index, new Turn(saved.id(), local.prompt(),
                                local.model() == null ? saved.model() : local.model(),
                                local.effort() == null ? saved.effort() : local.effort(),
                                saved.text(), local.step(), saved.status(), saved.error(), saved.seconds(),
                                saved.approvals(), local.attachments(), saved.steps() == null ? local.steps() : saved.steps(),
                                saved.promptSource(), saved.hasInlineMessages() || local.hasInlineMessages()));
                    }
                }
                afterPrevious = index + 1;
            }
            return List.copyOf(combined);
        }
    }

    private static final class RunningTurn {
        final UUID id;
        AgentRuntime executor;
        final UUID runtimeId = UUID.randomUUID();
        AgentTaskNotifications.Delivery onSuccess;

        // Called under the session lock, including when a lost terminal event is reconciled.
        void notifySuccess(Chat chat, String sessionTitle, String reply) {
            if (!"SUCCEEDED".equals(status) || onSuccess == null) return;
            var delivery = onSuccess;
            onSuccess = null;
            // The index uses the Summer ID while the chat is in memory, then the recorded thread ID.
            var thread = chat.provider == Provider.DEEPSEEK_HARNESS && chat.session != null
                    ? DeepSeekHistory.id(chat.runtimeId, chat.session.id()) : recordedThread(chat);
            var target = new AgentTaskNotifications.Target(chat.owner.tenantId(), chat.id,
                    chat.id.equals(thread) ? null : thread);
            long duration = seconds();
            Thread.startVirtualThread(() -> {
                try { delivery.send(target, sessionTitle, reply, duration); }
                catch (RuntimeException failure) {
                    org.slf4j.LoggerFactory.getLogger(AgentExecutionSessions.class)
                            .warn("Could not deliver completion notification for turn {}", id, failure);
                }
            });
        }

        final Map<UUID, Approval> approvals = new LinkedHashMap<>();
        final String prompt;
        final String model;
        final String effort;
        final String serviceTier;
        final PermissionPolicy policy;
        TurnAttachments attachments = TurnAttachments.EMPTY;
        final int desktopTurnsAtSubmit;
        long revision;
        CountDownLatch waiters;

        void changed() {
            revision++;
            if (waiters != null) {
                waiters.countDown();
                waiters = null;
            }
        }

        String messageId;
        final StringBuilder text = new StringBuilder();
        final Instant started = Instant.now();
        Instant ended;
        String sourceTurnId;
        boolean openRejected;
        boolean read;
        String status = "RUNNING";
        String error = "";
        final LinkedHashMap<String, StepChanged> steps = new LinkedHashMap<>();
        String step = "";

        RunningTurn(UUID id, String prompt, String model, String effort, PermissionPolicy policy, String serviceTier, int desktopTurnsAtSubmit) {
            this.desktopTurnsAtSubmit = desktopTurnsAtSubmit;
            this.serviceTier = serviceTier;
            this.policy = policy;
            this.id = id;
            this.prompt = prompt;
            this.model = model;
            this.effort = effort;
        }
        boolean running() { return ended == null; }
        long seconds() { return Duration.between(started, running() ? Instant.now() : ended).toSeconds(); }
        Turn view() { return view(id); }
        Turn view(UUID publicId) {
            return new Turn(publicId, prompt, model, effort, text.toString(), step, status, error,
                seconds(), List.copyOf(approvals.values()), List.copyOf(attachments.previews), List.copyOf(steps.values())); }
    }
    // The socket protocol retains its original status. HTTP also has a typed failure.
    private static ResponseStatusException executionConflict(SampleTransportReturnCode code, String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message, new SummerException(code));
    }

}
