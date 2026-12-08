package com.abluepoint.summer.sample.development;

import static com.abluepoint.summer.sample.development.AgentRuntime.*;

import com.abluepoint.summer.sample.runtimeconnection.LocalExecutionRuntimes;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletionStage;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@Configuration(proxyBeanMethods = false)
class AgentExecutionConfiguration {
    @Bean
    AgentExecutionProfiles agentExecutionProfiles(
            LocalExecutionRuntimes runtimes,
            @Value("${summer.development.execution.enterprise-id:}") String enterprise,
            @Value("${summer.development.execution.workspace:}") String workspace,
            @Value("${summer.development.execution.executable:}") String executable,
            @Value("${summer.development.execution.codex-home:}") String home,
            @Value("${summer.development.execution.desktop-workspace:}") String desktopWorkspace,
            @Value("${summer.development.execution.desktop-owner:}") String desktopOwner,
            @Value("${summer.development.execution.workspace-write:false}") boolean writable) throws IOException {
        if (enterprise.isBlank() || executable.isBlank() || workspace.isBlank() || home.isBlank())
            return new AgentExecutionProfiles(null, new AgentExecutionSessions("", null, null, false), null);
        Path root = Path.of(workspace).toRealPath();
        var active = new CodexAppServerRuntime.ActiveRuns();
        var base = sessions(enterprise, root, executable, home, writable, desktopOwner, runtimes, active);
        var shared = desktopWorkspace.isBlank() || desktopOwner.isBlank() ? base :
                sessions(enterprise, Path.of(desktopWorkspace).toRealPath(), executable, home, writable, desktopOwner, runtimes, active);
        return new AgentExecutionProfiles(new AgentExecutionSessions.Owner(enterprise, desktopOwner), base, shared);
    }

    private AgentExecutionSessions sessions(String enterprise, Path root, String executable, String home,
                                            boolean writable, String desktopOwner, LocalExecutionRuntimes runtimes,
                                            CodexAppServerRuntime.ActiveRuns active) throws IOException {
        var runtime = new CodexAppServerRuntime("web", Path.of(executable), root, Path.of(home),
                writable ? CodexAppServerRuntime.Sandbox.WORKSPACE_WRITE : CodexAppServerRuntime.Sandbox.READ_ONLY,
                Map.of("PATH", System.getenv().getOrDefault("PATH", "/usr/bin:/bin")), runtimes.roots(), active);
        return new AgentExecutionSessions(enterprise, root, runtime, writable, desktopOwner, runtime.desktopHistory(), runtimes);
    }
}

record AgentExecutionProfiles(AgentExecutionSessions.Owner desktopOwner, AgentExecutionSessions base,
                              AgentExecutionSessions desktop) implements AutoCloseable {
    @Override public void close() {
        base.clearAttachments();
        if (desktop != null && desktop != base) desktop.clearAttachments();
    }
    AgentExecutionSessions forOwner(AgentExecutionSessions.Owner owner) {
        return owner.equals(desktopOwner) ? desktop : base;
    }
}

final class AgentExecutionSessions {
    record Owner(String enterprise, String subject) {}
    record Summary(UUID id, String title, Instant updatedAt, String workspace, UUID runtimeId, UUID projectId, boolean readOnly, Boolean desktopRunning, boolean serverRunning) {
        Summary withDesktopRunning(boolean running) {
            return new Summary(id, title, updatedAt, workspace, runtimeId, projectId, readOnly, running, serverRunning);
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
                 List<LocalExecutionRuntimes.Option> runtimes, boolean suggestedPromptsAvailable, List<ExecutionProjects.Project> projects, boolean codexImportAvailable) {}
    record Approval(UUID id, String action, String summary) {}
    record Suggestion(String text) {}
    record Turn(UUID id, String prompt, String model, String effort, String text, String step, String status, String error, long seconds, List<Approval> approvals, List<TurnAttachments.Preview> attachments, List<StepChanged> steps) {
        public boolean isStepsDeferred() { return steps == null; }
        Turn(UUID id, String prompt, String model, String effort, String text, String step, String status, String error, long seconds, List<Approval> approvals) {
            this(id, prompt, model, effort, text, step, status, error, seconds, approvals, List.of(), null);
        }
    }
    record Detail(Summary session, List<Turn> turns, PermissionPolicy permissionPolicy, ContextUsage contextUsage) {
        Detail(Summary session, List<Turn> turns) { this(session, turns, PermissionPolicy.ASK, null); }
    }

    private static final int MAX_TEXT = 64 * 1024;
    private final boolean writable;
    private final String enterprise;
    private final Path workspace;
    private final AgentRuntime runtime;
    private final String desktopOwner;
    private final CodexDesktopHistory desktop;
    private final LocalExecutionRuntimes runtimes;
    private final Map<UUID, Chat> chats = new HashMap<>();

    AgentExecutionSessions(String enterprise, Path workspace, AgentRuntime runtime, boolean writable) {
        this(enterprise, workspace, runtime, writable, "", null);
    }

    AgentExecutionSessions(String enterprise, Path workspace, AgentRuntime runtime, boolean writable,
                           String desktopOwner, CodexDesktopHistory desktop) {
        this(enterprise, workspace, runtime, writable, desktopOwner, desktop, null);
    }

    AgentExecutionSessions(String enterprise, Path workspace, AgentRuntime runtime, boolean writable,
                           String desktopOwner, CodexDesktopHistory desktop, LocalExecutionRuntimes runtimes) {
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
        boolean ready = runtime != null && enterprise.equals(owner.enterprise());
        var models = ready ? runtime.models() : ModelCatalog.EMPTY;
        var rows = new LinkedHashMap<UUID,Summary>();
        if (sharesDesktop(owner)) {
            var imported = projects.stream().filter(p -> p.codexProjectId() != null).toList();
            (imported.isEmpty() ? desktop.list() : desktop.list(imported)).forEach(row -> rows.put(row.id(), row));
        }
        summaries(owner, sharesDesktop(owner) ? desktop.activeThreads() : null).forEach(row -> rows.merge(row.id(), row, (desktopRow, localRow) -> {
            var latest = desktopRow.updatedAt().isAfter(localRow.updatedAt()) ? desktopRow : localRow;
            return new Summary(latest.id(), latest.title(), latest.updatedAt(), latest.workspace(), latest.runtimeId(),
                    desktopRow.projectId(), desktopRow.readOnly(), localRow.serverRunning() ? Boolean.FALSE : desktopRow.desktopRunning(),
                    localRow.serverRunning());
        }));
        var options = ready && hasBindings(owner) ? runtimes.choices(enterprise, owner.subject()) : null;
        String defaultWorkspace = ready ? workspace.toString() : "";
        if (options != null) defaultWorkspace = options.size() == 1 ? options.getFirst().workspace() : "";
        return new Index(ready, ready && writable, defaultWorkspace,
                rows.values().stream().sorted(Comparator.comparing(Summary::updatedAt).reversed()).toList(), models, ready ? policies(owner) : List.of(),
                options, ready && runtime.provider() == Provider.CODEX_APP_SERVER, projects, sharesDesktop(owner));
    }

    record RuntimeConcurrency(UUID runtimeId, int currentConcurrency, int maxConcurrency) {}

    List<RuntimeConcurrency> concurrency(Owner owner) {
        if (!enterprise.equals(owner.enterprise()) || !(runtime instanceof CodexAppServerRuntime codex)) return List.of();
        boolean bound = hasBindings(owner);
        var result = new ArrayList<RuntimeConcurrency>();
        if (!bound || sharesDesktop(owner))
            result.add(new RuntimeConcurrency(null, codex.currentConcurrency(null, workspace), 1));
        if (bound) {
            for (var option : runtimes.choices(enterprise, owner.subject()))
                result.add(new RuntimeConcurrency(option.id(), codex.currentConcurrency(option.id(), workspace), option.maxConcurrency()));
        }
        return List.copyOf(result);
    }

    private boolean hasBindings(Owner owner) {
        return runtimes != null && runtimes.configuredFor(owner.subject());
    }

    private List<PermissionPolicy> policies(Owner owner) {
        if (!writable) return List.of(PermissionPolicy.ASK);
        return sharesDesktop(owner) ? List.of(PermissionPolicy.values())
                : List.of(PermissionPolicy.ASK, PermissionPolicy.AUTO_REVIEW);
    }

    CodexDesktopHistory desktopHistory(Owner owner) {
        if (!sharesDesktop(owner)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前账号未绑定本机 Codex");
        return desktop;
    }

    private boolean sharesDesktop(Owner owner) {
        return desktop != null && enterprise.equals(owner.enterprise()) && !desktopOwner.isBlank()
                && desktopOwner.equals(owner.subject());
    }

    private synchronized List<Summary> summaries(Owner owner, Set<String> activeDesktopThreads) {
        expire();
        return chats.values().stream().filter(chat -> chat.owner.equals(owner))
                .map(chat -> chat.summary(activeDesktopThreads)).sorted(Comparator.comparing(Summary::updatedAt).reversed()).toList();
    }

    synchronized UUID mappedProjectId(Owner owner, UUID chatId) {
        var chat = chats.get(chatId);
        return chat != null && chat.owner.equals(owner) && chat.mappedDirectory ? chat.projectId : null;
    }

    Detail detail(Owner owner, UUID chatId) { return detail(owner, chatId, null); }

    Detail detail(Owner owner, UUID chatId, UUID stepsTurnId) {
        synchronized (this) {
            expire();
            var chat = chats.get(chatId);
            if (chat != null && (chat.history == null || chat.last().running()
                    && (stepsTurnId == null || chat.last().id.equals(stepsTurnId)))) {
                var current = owned(owner, chatId);
                var detail = current.detail();
                if (current.session != null && !current.last().running() && sharesDesktop(owner))
                    return new Detail(current.summary(desktop.activeThreads()), detail.turns(), detail.permissionPolicy(), detail.contextUsage());
                return detail;
            }
        }
        if (!sharesDesktop(owner)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var detail = stepsTurnId == null ? desktop.read(chatId) : desktop.read(chatId, null, stepsTurnId);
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
            return new Detail(detail.session(), current.withDesktopTurns(detail.turns()), current.last().policy, current.contextUsage);
        }
    }

    ExecutionDocument document(Owner owner, UUID chatId, UUID turnId, int offset) throws IOException {
        if (runtime == null || !enterprise.equals(owner.enterprise())) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var detail = detail(owner, chatId);
        var turn = detail.turns().stream().filter(item -> item.id().equals(turnId)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到文档所属的会话消息"));
        var session = detail.session();
        Path directory = session.workspace() == null ? workspace : Path.of(session.workspace());
        var roots = new ArrayList<Path>();
        if (session.runtimeId() == null) roots.add(workspace);
        if (hasBindings(owner)) {
            for (var option : runtimes.choices(enterprise, owner.subject())) {
                Path permitted = Path.of(option.workspace());
                if (option.id().equals(session.runtimeId()) && directory.startsWith(permitted)) roots.add(directory);
                else if (session.runtimeId() == null && sharesDesktop(owner)) roots.add(permitted);
            }
        }
        return ExecutionDocument.open(turn.text(), offset, directory, roots);
    }

    Suggestion suggestion(Owner owner, UUID chatId, UUID runId) {
        SourceTurn source = suggestionSource(owner, chatId, runId);
        return new Suggestion(source == null ? null : runtime.suggestNextMessage(source).orElse(null));
    }

    private SourceTurn suggestionSource(Owner owner, UUID chatId, UUID runId) {
        synchronized (this) {
            expire();
            if (chats.containsKey(chatId)) {
                var chat = owned(owner, chatId);
                var turn = chat.last();
                if (chat.history == null || turn.running() || turn.id.equals(runId)) {
                    if (!turn.id.equals(runId) || !"SUCCEEDED".equals(turn.status)
                            || chat.session == null || turn.sourceTurnId == null) return null;
                    if (sharesDesktop(owner) && desktop.activeThreads().contains(chat.session.id())) return null;
                    return new SourceTurn(chat.session, turn.sourceTurnId);
                }
            }
        }
        if (!sharesDesktop(owner)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var detail = desktop.read(chatId);
        if (Boolean.TRUE.equals(detail.session().desktopRunning())) return null;
        var turns = detail.turns();
        if (turns.isEmpty()) return null;
        var last = turns.getLast();
        return last.id().equals(runId) && "SUCCEEDED".equals(last.status())
                ? new SourceTurn(new SessionRef(runtime.provider(), chatId.toString()), runId.toString()) : null;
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
        if (policy == null) policy = PermissionPolicy.ASK;
        if (!policies(owner).contains(policy))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前账号或工作区未启用此权限策略");
        synchronized (this) {
            var chat = chats.get(chatId);
            if (chatId.equals(runId) || !sharesDesktop(owner) || chat != null && (chat.history == null
                    || chat.last().running() || chat.turns.stream().anyMatch(t -> t.id.equals(runId))))
                return start(owner, chatId, runId, prompt, model, effort, policy, null, attachments, selectedRuntime, serviceTier, project);
        }
        var imported = desktop.read(chatId);
        return start(owner, chatId, runId, prompt, model, effort, policy, imported, attachments, selectedRuntime, serviceTier, project);
    }

    private synchronized Detail start(Owner owner, UUID chatId, UUID runId, String prompt, String model,
                                      String effort, PermissionPolicy policy, Detail imported, TurnAttachments attachments, UUID selectedRuntime, String serviceTier, ExecutionProjects.Project project) {
        if (runtime == null || !enterprise.equals(owner.enterprise()))
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "当前企业尚未配置执行工作区");
        expire();
        boolean first = !chats.containsKey(chatId) && (chatId.equals(runId) || imported != null);
        if (first && chats.size() >= 64) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "会话数量已达上限");
        Chat chat = first ? newChat(owner, chatId, prompt, imported, project == null ? selectedRuntime : project.runtimeId(), project) : owned(owner, chatId);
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
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "会话绑定的运行时当前不可用"));
        if (!first && (chat.last().running() || chat.session == null || chat.last().status.equals("UNKNOWN")))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前会话无法续接");
        if (chat.turns.size() >= 32) throw new ResponseStatusException(HttpStatus.CONFLICT, "请新建会话继续");
        CodexDesktopHistory.Source desktopProject = null;
        if (chat.projectId != null) {
            var option = runtimes.choices(enterprise, owner.subject()).stream().filter(r -> r.id().equals(chat.runtimeId))
                    .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "项目运行时当前不可用"));
            if (chat.mappedDirectory) {
                if (project == null || !option.id().equals(project.runtimeId()) || !chat.workspace.toString().equals(project.localDirectory()))
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "项目的目录映射已变更，请重新打开项目");
                desktopProject = desktopHistory(owner).projects().stream()
                        .filter(source -> source.id().equals(project.codexProjectId()) && source.roots().contains(project.localDirectory()))
                        .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "本机 Codex 已移除该项目或目录，请更新项目映射"));
            } else {
                ExecutionProjects.directory(option, chat.workspace.toString());
            }
        }
        if (sharesDesktop(owner) && ((imported != null && Boolean.TRUE.equals(imported.session().desktopRunning()))
                || desktop.activeThreads().contains(chat.session != null ? chat.session.id() : chatId.toString())))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "客户端执行中，请等待本轮结束");
        if (imported != null) {
            chat.history = imported.turns();
            chat.session = new SessionRef(runtime.provider(), chatId.toString());
        }
        var turn = new RunningTurn(runId, prompt, model, effort, policy, serviceTier,
                imported == null ? 0 : imported.turns().size());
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
            result = runtime instanceof CodexAppServerRuntime codex
                    ? codex.execute(request, event -> event(chat, turn, event.payload()), chat.runtimeId, maxConcurrency, desktopProject)
                    : runtime.execute(request, event -> event(chat, turn, event.payload()));
        } catch (java.util.concurrent.RejectedExecutionException capacity) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "运行时已达到最大并发数，请稍后重试");
        } catch (IllegalArgumentException unavailable) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "工作区正在执行或暂不可用");
        }
        if (attachments != TurnAttachments.EMPTY) attachments.retained = true;
        chat.turns.add(turn);
        chat.updated = turn.started;
        chats.put(chatId, chat);
        result.whenComplete((finished, problem) -> finish(chat, turn, finished, problem));
        return chat.detail();
    }

    private Chat newChat(Owner owner, UUID chatId, String prompt, Detail imported, UUID selectedRuntime, ExecutionProjects.Project project) {
        if (imported == null && hasBindings(owner)) {
            var options = runtimes.choices(enterprise, owner.subject());
            var selected = options.stream().filter(option -> selectedRuntime == null
                    ? options.size() == 1 : selectedRuntime.equals(option.id())).findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "请选择在线且已上报可用目录的运行时"));
            var root = Path.of(selected.workspace());
            var directory = project == null ? root : Path.of(project.localDirectory());
            boolean mappedDirectory = project != null && project.codexProjectId() != null && !directory.startsWith(root);
            return new Chat(owner, chatId, prompt, selected.id(), directory, project == null ? null : project.id(), mappedDirectory);
        }
        if (selectedRuntime != null)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "此会话无法使用所选运行时");
        return new Chat(owner, chatId, imported == null ? prompt : imported.session().title(), null, workspace, null, false);
    }

    CompletionStage<ControlReceipt> stop(Owner owner, UUID chatId, UUID runId) {
        RunningTurn turn = activeTurn(owner, chatId, runId);
        return runtime.interrupt(turn.runtimeId);
    }

    CompletionStage<ControlReceipt> approve(Owner owner, UUID chatId, UUID runId, UUID interactionId, boolean allow) {
        RunningTurn turn = activeTurn(owner, chatId, runId);
        return runtime.respond(turn.runtimeId, interactionId, allow ? ApprovalDecision.APPROVE_ONCE : ApprovalDecision.DENY);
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
            if (step.kind().equals("commentary") && step.stepId().equals(turn.messageId)) turn.text.setLength(0);
            turn.steps.put(step.stepId(), step);
            if (turn.steps.size() > CodexSteps.LIMIT) turn.steps.pollFirstEntry();
            turn.step = step.label();
        }
    }

    private synchronized void finish(Chat chat, RunningTurn turn, RunResult result, Throwable problem) {
        turn.approvals.clear();
        turn.ended = Instant.now();
        chat.updated = turn.ended;
        turn.status = problem == null ? result.status().name() : "UNKNOWN";
        if (problem != null) turn.error = "执行结果未知";
        else {
            turn.sourceTurnId = result.sourceTurnId();
            result.finalText().filter(s -> !s.isBlank()).ifPresent(s -> {
                turn.text.setLength(0);
                turn.text.append(s, 0, Math.min(s.length(), MAX_TEXT));
            });
            turn.error = result.failure().map(Failure::message).orElse("");
        }
    }

    private static final class Chat {
        final Owner owner;
        final UUID id;
        final String title;
        final UUID runtimeId;
        final UUID projectId;
        final boolean mappedDirectory;
        final Path workspace;
        final List<RunningTurn> turns = new ArrayList<>();
        Instant updated = Instant.now();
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
            this.title = prompt.lines().findFirst().orElse(prompt).strip();
        }

        RunningTurn last() { return turns.getLast(); }
        Summary summary(Set<String> activeDesktopThreads) {
            boolean serverRunning = last().running();
            Boolean desktopRunning = activeDesktopThreads != null && session != null
                    ? !serverRunning && activeDesktopThreads.contains(session.id()) : null;
            return new Summary(id, title.substring(0, Math.min(60, title.length())), updated, workspace.toString(),
                    runtimeId, projectId, false, desktopRunning, serverRunning);
        }
        Detail detail() {
            if (history == null) return new Detail(summary(null), turns.stream().map(RunningTurn::view).toList(), last().policy, contextUsage);
            return new Detail(summary(null), withDesktopTurns(history), last().policy, contextUsage);
        }

        List<Turn> withDesktopTurns(List<Turn> recorded) {
            var combined = new ArrayList<>(recorded);
            int inserted = 0;
            int afterPrevious = 0;
            for (var web : turns) {
                int index = 0;
                while (index < combined.size() && !combined.get(index).id().toString().equals(web.sourceTurnId)) index++;
                if (index == combined.size()) {
                    // The provider can reject a resume before recording a turn, or publish it after our response.
                    index = Math.max(afterPrevious, Math.min(web.desktopTurnsAtSubmit + inserted, combined.size()));
                    combined.add(index, web.view());
                    inserted++;
                } else {
                    var saved = combined.get(index);
                    if (!web.status.equals(saved.status()) || !web.error.isEmpty() || saved.text().isEmpty() && !web.text.isEmpty()) {
                        combined.set(index, web.view(saved.id()));
                    }
                }
                afterPrevious = index + 1;
            }
            return List.copyOf(combined);
        }
    }

    private static final class RunningTurn {
        final UUID id;
        final UUID runtimeId = UUID.randomUUID();
        final Map<UUID, Approval> approvals = new LinkedHashMap<>();
        final String prompt;
        final String model;
        final String effort;
        final String serviceTier;
        final PermissionPolicy policy;
        TurnAttachments attachments = TurnAttachments.EMPTY;
        final int desktopTurnsAtSubmit;
        String messageId;
        final StringBuilder text = new StringBuilder();
        final Instant started = Instant.now();
        Instant ended;
        String sourceTurnId;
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
        Turn view() { return view(id); }
        Turn view(UUID publicId) {
            return new Turn(publicId, prompt, model, effort, text.toString(), step, status, error,
                Duration.between(started, running() ? Instant.now() : ended).toSeconds(), List.copyOf(approvals.values()), List.copyOf(attachments.previews), List.copyOf(steps.values())); }
    }
}
