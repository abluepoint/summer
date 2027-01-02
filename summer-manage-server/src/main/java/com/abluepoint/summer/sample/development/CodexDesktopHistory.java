package com.abluepoint.summer.sample.development;

import static com.abluepoint.summer.sample.development.AgentExecutionSessions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.time.Duration;
import java.util.*;
import java.util.function.BiPredicate;
import java.util.function.Function;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Local desktop history shared with the configured Summer account. */
final class CodexDesktopHistory {
    private static final Set<String> INTERACTIVE_SOURCES = Set.of("vscode", "cli", "appServer");
    private static final Set<String> CONVERSATION_TYPES = Set.of("user", "agent_created_thread");
    private final Path workspace;
    private final CodexConnection.Open open;

    private final Path codexHome;
    private final Function<List<Source>, List<ExecutionProjects.Project>> projectBindings;
    private final BiPredicate<UUID, Path> additionalRoot;

    CodexDesktopHistory(Path workspace, Path codexHome, CodexConnection.Open open) {
        this(workspace, codexHome, open, null, (id, path) -> false);
    }

    CodexDesktopHistory(Path workspace, Path codexHome, CodexConnection.Open open,
                        Function<List<Source>, List<ExecutionProjects.Project>> projectBindings,
                        BiPredicate<UUID, Path> additionalRoot) {
        this.codexHome = codexHome;
        this.workspace = workspace;
        this.open = open;
        this.projectBindings = projectBindings;
        this.additionalRoot = additionalRoot;
    }

    CodexDesktopHistory withProjects(Function<List<Source>, List<ExecutionProjects.Project>> bindings) {
        return new CodexDesktopHistory(workspace, codexHome, open, bindings, additionalRoot);
    }

    CodexDesktopHistory(Path workspace, CodexConnection.Open open) {
        this(workspace, null, open);
    }

    // A separate stdio app server sees desktop threads as notLoaded. The desktop app
    // maintains this set across start/finish, including turns not yet in history.
    Set<String> activeThreads() {
        if (codexHome == null) {
            try (var rpc = CodexQueries.connectorQuery(open, Duration.ofSeconds(30))) {
                return remoteActivity(rpc);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw unavailable();
            } catch (IOException failure) {
                throw unavailable();
            }
        }
        var activityDatabase = codexHome.resolve("sqlite/codex.db");
        if (Files.notExists(activityDatabase)) return Set.of();
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + activityDatabase.toUri() + "?mode=ro");
             var query = db.createStatement()) {
            try (var tables = query.executeQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='active_chat_turns'")) {
                if (!tables.next()) return Set.of(); // Older desktop versions only expose protocol status.
            }
            var ids = new HashSet<String>();
            try (var active = query.executeQuery("SELECT DISTINCT thread_id FROM active_chat_turns")) {
                while (active.next()) ids.add(active.getString(1));
            }
            return ids;
        } catch (SQLException failed) {
            throw unavailable();
        }
    }

    private Set<String> remoteActivity(CodexQueries rpc) throws IOException, InterruptedException {
        var ids = new HashSet<String>();
        for (var id : rpc.call("summer/activeThreads", Map.of()).path("ids")) {
            if (id.isString()) ids.add(id.asString());
        }
        return ids;
    }

    private Set<String> activeThreads(CodexQueries rpc) throws IOException, InterruptedException {
        return codexHome == null ? remoteActivity(rpc) : activeThreads();
    }

    List<Summary> list() {
        try (var rpc = new CodexQueries(open)) {
            return threads(rpc, activeThreads(rpc));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException failed) {
            throw unavailable();
        }
    }

    record Source(UUID id, String name, List<String> roots) {}

    List<Source> projects() { return projects(false); }

    List<Source> projects(boolean includeUnavailable) {
        try (var rpc = connection()) {
            return catalog(rpc, includeUnavailable && codexHome == null).sources();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException failed) {
            throw unavailable();
        }
    }

    private CodexQueries connection() throws IOException, InterruptedException {
        return new CodexQueries(open, Duration.ofSeconds(30), true);
    }

    private static List<Source> sources(CodexQueries rpc) throws IOException, InterruptedException {
        return catalog(rpc, false).sources();
    }

    private record Catalog(List<Source> sources, Map<String, Integer> pins) {}

    private static Catalog catalog(CodexQueries rpc, boolean includeUnavailable) throws IOException, InterruptedException {
        var result = new ArrayList<Source>();
        var pins = new HashMap<String, Integer>();
        Map<String, Object> params = includeUnavailable ? Map.of("limit", 100, "summerCatalog", true) : Map.of("limit", 100);
        for (var project : pages(rpc, "project/list", params)) {
            var roots = new ArrayList<String>();
            for (var root : project.path("roots")) roots.add(root.path("path").asString());
            var id = project.path("id").asString();
            result.add(new Source(UUID.fromString(id), project.path("name").asString(), roots));
            int position = project.path("summerPinPosition").asInt(-1);
            if (position >= 0) pins.put(id, position);
        }
        return new Catalog(result, pins);
    }

    // project/move controls ordinary ordering. The desktop owns a separate list of legacy project IDs.
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private record Pins(List<String> keys, Map<String, String> aliases) {
        String source(String key) { return aliases.getOrDefault(key, key); }
    }

    private Pins pinSettings(java.sql.Connection db) throws SQLException {
        var keys = new ArrayList<String>();
        var aliases = new HashMap<String, String>();
        try (var query = db.createStatement();
             var rows = query.executeQuery("""
                     SELECT key, value FROM settings WHERE scope='global' AND key IN
                     ('pinned-project-ids', 'app-server-project-id-by-legacy-project-id-by-host')
                     """)) {
            while (rows.next()) {
                var value = JSON.readTree(rows.getString(2));
                if ("pinned-project-ids".equals(rows.getString(1))) {
                    if (!value.isArray()) throw new SQLException("Invalid desktop pin list");
                    for (var item : value) {
                        if (!item.isString()) throw new SQLException("Invalid desktop pin");
                        keys.add(item.asString());
                    }
                } else {
                    var host = value.path("local:" + codexHome);
                    for (var entry : host.properties()) {
                        if (!entry.getValue().isString()) throw new SQLException("Invalid desktop alias");
                        aliases.put(entry.getKey(), entry.getValue().asString());
                    }
                }
            }
        }
        return new Pins(keys, aliases);
    }

    List<UUID> localPinnedProjects(List<ExecutionProjects.Project> projects) {
        if (codexHome == null || projects.isEmpty()) return List.of();
        var settings = codexHome.resolve(".codex-global-state.sqlite");
        if (!Files.isRegularFile(settings)) return List.of();
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + settings.toUri() + "?mode=ro&busy_timeout=100")) {
            var pins = pinSettings(db);
            var order = new HashMap<String, Integer>();
            for (var key : pins.keys()) order.put(pins.source(key), order.size());
            return pinnedProjects(projects, order);
        } catch (SQLException | tools.jackson.core.JacksonException ignored) {
            return List.of(); // Older clients may not expose these optional preferences.
        }
    }

    void setProjectPin(UUID sourceId, boolean pinned) {
        try (var rpc = connection()) {
            if (sources(rpc).stream().noneMatch(p -> p.id().equals(sourceId) && !p.roots().isEmpty()))
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Codex 项目不存在");
            if (codexHome == null) {
                var result = rpc.call("summer/projectPin", Map.of("projectId", sourceId, "pinned", pinned));
                if (!result.path("pinned").isBoolean() || result.path("pinned").asBoolean() != pinned)
                    throw new IOException("Unconfirmed desktop pin");
            } else setLocalPin(sourceId.toString(), pinned);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException | SQLException | tools.jackson.core.JacksonException failure) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "无法更新 Codex 置顶，请检查桌面项目和连接器版本后重试");
        }
    }

    void setLocalPin(String source, boolean pinned) throws SQLException {
        var settings = codexHome.resolve(".codex-global-state.sqlite");
        if (!Files.isRegularFile(settings) || Files.isSymbolicLink(settings)) throw new SQLException("No desktop settings");
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + settings.toUri() + "?mode=rw&busy_timeout=1000")) {
            db.setAutoCommit(false);
            var pins = pinSettings(db);
            boolean present = pins.keys().removeIf(key -> source.equals(pins.source(key)));
            if (present == pinned) return;
            if (pinned) {
                var aliases = pins.aliases().keySet().stream().filter(k -> source.equals(pins.source(k))).toList();
                if (aliases.size() != 1) throw new SQLException("No unique desktop project");
                pins.keys().addFirst(aliases.getFirst());
            }
            try (var write = db.prepareStatement("""
                    INSERT INTO settings(scope,key,value) VALUES ('global','pinned-project-ids',?)
                    ON CONFLICT(scope,key) DO UPDATE SET value=excluded.value
                    """)) {
                write.setString(1, JSON.writeValueAsString(pins.keys()));
                write.executeUpdate();
            }
            db.commit();
        }
    }

    private static List<UUID> pinnedProjects(List<ExecutionProjects.Project> projects, Map<String, Integer> pins) {
        return projects.stream().filter(p -> p.codexProjectId() != null && pins.containsKey(p.codexProjectId().toString()))
                .sorted(Comparator.comparingInt(p -> pins.get(p.codexProjectId().toString())))
                .map(ExecutionProjects.Project::id).toList();
    }

    // Older desktop sessions carry only cwd. Resolve overlapping roots against the whole desktop catalog.
    static Map<String, UUID> legacyRoots(List<Source> catalog) {
        var roots = new HashMap<String, UUID>();
        for (var project : catalog)
            if (!project.roots().isEmpty()) roots.putIfAbsent(project.roots().getFirst(), project.id());
        for (var project : catalog)
            for (var root : project.roots()) roots.putIfAbsent(root, project.id());
        return roots;
    }

    // Cross-account access requires both a live Codex root and a Summer binding.
    // Resolve legacy cwd-only threads against the full catalog before filtering.
    private final class ProjectScope {
        private final Map<String, UUID> roots;
        private final Map<UUID, Source> sources = new HashMap<>();
        private final Map<UUID, ExecutionProjects.Project> projects = new HashMap<>();

        ProjectScope(List<Source> catalog, List<ExecutionProjects.Project> bindings) {
            roots = legacyRoots(catalog);
            for (var source : catalog) sources.put(source.id(), source);
            for (var project : bindings) {
                var source = sources.get(project.codexProjectId());
                if (source != null && source.roots().contains(project.localDirectory()))
                    projects.put(source.id(), project);
            }
        }

        ExecutionProjects.Project resolve(JsonNode thread) {
            String cwd = thread.path("cwd").asString("");
            UUID id = roots.get(cwd);
            if (thread.hasNonNull("projectId")) {
                try { id = UUID.fromString(thread.path("projectId").asString("")); }
                catch (IllegalArgumentException invalid) { return null; }
            }
            var project = projects.get(id);
            if (project == null || !sources.get(id).roots().contains(cwd)) return null;
            return project.localDirectory().equals(cwd) || additionalRoot.test(id, Path.of(cwd)) ? project : null;
        }
    }

    record IndexSnapshot(List<ExecutionProjects.Project> projects, List<Summary> sessions, Set<String> activeThreads,
                         List<UUID> pinnedProjectIds) {}

    IndexSnapshot index(Function<List<Source>, List<ExecutionProjects.Project>> projectBindings) {
        try (var rpc = connection()) {
            var catalog = catalog(rpc, false);
            var sources = catalog.sources();
            var projects = projectBindings.apply(sources);
            var imported = projects.stream().filter(project -> project.codexProjectId() != null).toList();
            var active = activeThreads(rpc);
            return new IndexSnapshot(projects, imported.isEmpty() ? threads(rpc, active)
                    : importedThreads(rpc, sources, imported, active), active, pinnedProjects(imported, catalog.pins()));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException failed) {
            throw unavailable();
        }
    }

    List<Summary> list(List<ExecutionProjects.Project> imported) {
        try (var rpc = connection()) {
            return importedThreads(rpc, sources(rpc), imported, activeThreads(rpc));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException failed) {
            throw unavailable();
        }
    }

    private List<Summary> importedThreads(CodexQueries rpc, List<Source> sources, List<ExecutionProjects.Project> imported,
                                          Set<String> active) throws IOException, InterruptedException {
        var scope = new ProjectScope(sources, imported);
        var result = new ArrayList<Summary>();
        Set<UUID> ungrouped = new HashSet<>();
        for (var thread : pages(rpc, "thread/list", Map.of("currentAccountOnly", false, "modelProviders", List.of(), "limit", 100))) {
            if (!sharedThread(thread)) continue;
            var project = scope.resolve(thread);
            if (project != null) result.add(summary(thread, project.id(), active));
            else if (workspace.toString().equals(thread.path("cwd").asString("")))
                ungrouped.add(UUID.fromString(thread.path("id").asString()));
        }
        // Unmapped workspace chats retain the original Codex account boundary.
        if (!ungrouped.isEmpty())
            for (var row : threads(rpc, active))
                if (ungrouped.contains(row.id()) && workspace.toString().equals(row.workspace())) result.add(row);
        return result;
    }

    Summary createBranch(UUID id) {
        try (var rpc = connection()) {
            var parent = visibleThread(rpc, id, null).summary();
            // Freeze the branch at a finished turn even if the desktop starts another one.
            var turns = rpc.call("thread/turns/list", Map.of("threadId", id.toString(), "itemsView", "notLoaded",
                    "limit", 2, "sortDirection", "desc")).path("data");
            if (!turns.isArray()) throw new IOException("Invalid turn page");
            var latest = turns.get(0);
            boolean writing = parent.writerBusy() || Boolean.TRUE.equals(parent.desktopRunning());
            var last = turns.valueStream().filter(turn -> Set.of("SUCCEEDED", "FAILED", "INTERRUPTED")
                    .contains(turnStatus(turn, turn == latest, writing))).findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "请等当前回合结束后再创建聊天分支"));
            var branch = rpc.call("thread/fork", Map.of("threadId", id.toString(),
                    "lastTurnId", UUID.fromString(last.path("id").asString("")).toString(),
                    "cwd", parent.workspace(), "excludeTurns", true, "deferGoalContinuation", true))
                    .path("thread");
            if (!sharedThread(branch) || !parent.workspace().equals(branch.path("cwd").asString(""))
                    || !id.toString().equals(branch.path("forkedFromId").asString(""))
                    || id.toString().equals(branch.path("id").asString("")))
                throw new IOException("Unexpected Codex branch");
            // thread/list may omit forkedFromId even though thread/read returns it.
            // Name only the new thread and never retry the fork if naming failed.
            var child = summary(branch, null, Set.of());
            try {
                rpc.call("thread/name/set", Map.of("threadId", child.id().toString(), "name", child.title()));
            } catch (IOException nameUnavailable) {
                // The branch already exists and remains usable under its original preview.
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return child;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException | IllegalArgumentException failure) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "未能确认创建聊天分支的结果，请刷新会话列表并检查运行时连接");
        }
    }

    private record Membership(Summary summary, ExecutionProjects.Project project) {}

    private Membership visibleThread(CodexQueries rpc, UUID id, ExecutionProjects.Project project)
            throws IOException, InterruptedException {
        // The normal detail and resume routes carry just a thread ID. Rebuild the
        // owner's bindings here, without trusting a prior sidebar snapshot.
        if (project != null || projectBindings != null) {
            var catalog = sources(rpc);
            var scope = new ProjectScope(catalog, project != null ? List.of(project) : projectBindings.apply(catalog));
            if (!scope.projects.isEmpty()) {
                var row = findThread(rpc, id, false);
                var bound = row == null ? null : scope.resolve(row);
                if (bound != null) return new Membership(summary(row, bound.id(), Set.of()).withRuntime(bound.runtimeId()), bound);
            }
            if (project != null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        var row = findThread(rpc, id, true);
        if (row == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return new Membership(summary(row, null, Set.of()), null);
    }

    private JsonNode findThread(CodexQueries rpc, UUID id, boolean currentAccountOnly)
            throws IOException, InterruptedException {
        var params = new HashMap<String, Object>(Map.of("currentAccountOnly", currentAccountOnly,
                "modelProviders", List.of(), "limit", 100, "includedThreadIds", List.of(id.toString())));
        if (currentAccountOnly && codexHome != null) params.put("cwd", workspace.toString());
        for (var row : pages(rpc, "thread/list", params)) {
            if (id.toString().equals(row.path("id").asString("")) && sharedThread(row)
                    && (!params.containsKey("cwd") || workspace.toString().equals(row.path("cwd").asString(""))))
                return row;
        }
        return null;
    }

    private record CheckedThread(Summary summary, JsonNode thread) {}

    private CheckedThread checkedThread(CodexQueries rpc, UUID id, ExecutionProjects.Project project)
            throws IOException, InterruptedException {
        var membership = visibleThread(rpc, id, project);
        var summary = membership.summary();
        var detail = rpc.call("thread/read", Map.of("threadId", id.toString()));
        var thread = detail.path("thread");
        if (!sharedThread(thread) || !id.toString().equals(thread.path("id").asString())
                || !summary.workspace().equals(thread.path("cwd").asString(""))
                || membership.project() != null && thread.hasNonNull("projectId")
                    && !membership.project().codexProjectId().toString().equals(thread.path("projectId").asString("")))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return new CheckedThread(summary.withReadState(readState(detail.path("readState"))), thread);
    }

    private static ReadState readState(JsonNode receipt) {
        var revision = receipt.path("revision").asString("");
        if (revision.isBlank() || !receipt.has("firstUnread")) return null;
        return new ReadState(receipt.hasNonNull("firstUnread"), revision);
    }

    void markRead(UUID id, ExecutionProjects.Project project, String expectedRevision) {
        try (var rpc = connection()) {
            var checked = checkedThread(rpc, id, project);
            var receipt = checked.summary().readState();
            if (receipt == null || !expectedRevision.equals(receipt.revision()) || active(checked.thread()))
                throw readConflict();
            if (!receipt.unread()) return;
            var result = rpc.call("thread/readState/update", Map.of("threadId", id.toString(),
                    "operation", Map.of("type", "read"), "expectedRevision", expectedRevision));
            var updated = readState(result.path("readState"));
            if (updated == null || updated.unread()) throw readConflict();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException failure) {
            throw unavailable();
        }
    }

    GeneratedImage image(UUID threadId, ExecutionProjects.Project project, UUID turnId, String imageId) {
        try (var rpc = connection()) {
            var checked = checkedThread(rpc, threadId, project);
            if (GeneratedImage.isScreenshot(imageId)) {
                return GeneratedImage.screenshot(rpc, threadId, turnId, imageId, outputRoot(checked, project));
            }
            return GeneratedImage.read(rpc, threadId, turnId, imageId);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException failed) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "暂时无法读取原图，请检查运行时连接和版本后重试");
        }
    }

    private Path outputRoot(CheckedThread checked, ExecutionProjects.Project project) {
        Path cwd = Path.of(checked.summary().workspace());
        if (!cwd.isAbsolute() || !cwd.equals(cwd.normalize())
                || project != null && !cwd.startsWith(Path.of(project.localDirectory())))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        // A remote cwd always belongs to the connector, even if the path exists on this server.
        return codexHome == null ? null : cwd;
    }

    void file(UUID threadId, ExecutionProjects.Project project, UUID turnId, String fileId,
              TurnOutput.Destination destination) {
        if (fileId.startsWith("upload-")) throw TurnOutput.attachmentMissing();
        try (var rpc = new CodexQueries(open, Duration.ofMinutes(10), true)) {
            var checked = checkedThread(rpc, threadId, project);
            TurnOutput.download(rpc, threadId, turnId, fileId, outputRoot(checked, project), codexHome, destination);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException failed) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "文件传输中断，请检查运行时连接和版本后重试", failed);
        }
    }

    Detail read(UUID id) { return read(id, null); }

    Detail read(UUID id, ExecutionProjects.Project project) {
        return read(id, project, null);
    }

    private static String turnStatus(JsonNode row, boolean latest, boolean writing) {
        return switch (row.path("status").asString("")) {
            case "completed" -> "SUCCEEDED";
            case "failed" -> "FAILED";
            case "inProgress" -> "DESKTOP_RUNNING";
            case "interrupted" -> {
                // A separate App Server reports an unfinished turn as interrupted.
                // An idle writer can keep the lock after a real stop, including a 0 ms turn.
                if (latest && !row.hasNonNull("completedAt") && !row.hasNonNull("durationMs")) {
                    if (writing) yield "DESKTOP_RUNNING";
                    if (row.hasNonNull("startedAt")) yield "UNKNOWN";
                }
                yield "INTERRUPTED";
            }
            default -> "UNKNOWN";
        };
    }

    Detail read(UUID id, ExecutionProjects.Project project, UUID stepsTurnId) {
        return read(id, project, stepsTurnId, null);
    }

    Detail read(UUID id, ExecutionProjects.Project project, UUID stepsTurnId, String commandStepId) {
        try (var rpc = project == null && projectBindings == null && stepsTurnId == null ? new CodexQueries(open) : connection()) {
            var checked = checkedThread(rpc, id, project);
            var summary = checked.summary();
            var thread = checked.thread();
            var turns = new ArrayList<Turn>();
            var params = Map.<String,Object>of("threadId", id.toString(), "itemsView", "summary", "limit", 10, "sortDirection", "asc");
            var rows = pages(rpc, "thread/turns/list", params);
            var latestRow = rows.isEmpty() ? null : rows.getLast();
            boolean running = activeThreads(rpc).contains(id.toString()) || active(thread)
                    || Boolean.TRUE.equals(summary.desktopRunning());
            for (var row : rows) {
                var prompt = new StringJoiner("\n");
                var attachments = new ArrayList<TurnAttachments.Preview>();
                JsonNode answer = null;
                String opener = null;
                boolean dot = false;
                boolean messages = false;
                for (var item : row.path("items")) {
                    if (!CodexMessages.visible(item)) continue;
                    var delegated = CodexMessages.delegation(item);
                    if (!delegated.isEmpty() && opener == null && !item.path("isSteer").asBoolean(false)) {
                        opener = item.path("id").asString("");
                        prompt.add(delegated);
                        dot = true;
                    } else if ("userMessage".equals(item.path("type").asString("")) && opener == null
                            && !CodexMessages.isReply(CodexMessages.userText(item))) {
                        opener = item.path("id").asString("");
                        CodexDesktopPrompt.append(item, prompt, attachments);
                    } else if (CodexMessages.finalAnswer(item) && !item.path("text").asString("").isBlank()) {
                        messages |= answer != null;
                        answer = item;
                    } else if (!delegated.isEmpty() || CodexMessages.inline(item)
                            || "userMessage".equals(item.path("type").asString(""))) {
                        messages = true;
                        answer = null;
                    }
                }
                boolean latest = row == latestRow;
                String status = turnStatus(row, latest, running || summary.writerBusy());
                long seconds = row.path("durationMs").asLong(0) / 1000;
                if (latest && ("DESKTOP_RUNNING".equals(status) || running && "UNKNOWN".equals(status)
                        && !row.hasNonNull("completedAt"))) {
                    status = "DESKTOP_RUNNING";
                    running = true;
                    long now = Instant.now().getEpochSecond();
                    seconds = Math.max(0, now - row.path("startedAt").asLong(now));
                }
                var turnId = UUID.fromString(row.path("id").asString());
                turns.add(new Turn(turnId, prompt.toString(),
                        latest ? thread.path("model").asString(null) : null,
                        latest ? thread.path("reasoningEffort").asString(null) : null,
                        answer == null ? "" : answer.path("text").asString(""), "", status, "FAILED".equals(status)
                                ? CodexAppServerRuntime.failureReason(CodexAppServerRuntime.turnFailure(row.path("error"))).message()
                                : "", seconds, List.of(), List.copyOf(attachments),
                        turnId.equals(stepsTurnId) ? recentSteps(rpc, id, turnId, opener,
                                answer == null ? null : answer.path("id").asString(""), commandStepId) : null,
                        dot ? "dot" : null, messages || dot));
            }
            return new Detail(summary.withDesktopRunning(running), turns, AgentRuntime.PermissionPolicy.ASK,
                    ClientAgentRuntime.contextUsage(thread.path("summerContextUsage")));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException failed) {
            throw unavailable();
        }
    }

    private static List<AgentRuntime.StepChanged> recentSteps(CodexQueries rpc, UUID threadId, UUID turnId,
                                                             String opener, String answer, String commandStepId)
            throws IOException, InterruptedException {
        var params = new HashMap<String, Object>(Map.of("threadId", threadId.toString(), "turnId", turnId.toString(),
                "limit", 64, "sortDirection", "asc", "deferImages", true,
                "deferOutput", Map.of("commandExecution", true, "mcpToolCall", true)));
        var steps = new LinkedHashMap<String, AgentRuntime.StepChanged>();
        var cursors = new HashSet<String>();
        String previous = null;
        do {
            var page = rpc.call("thread/items/list", params);
            for (var entry : page.path("data")) {
                if (entry.hasNonNull("turnId") && !turnId.toString().equals(entry.path("turnId").asString())) continue;
                var item = entry.path("item");
                String id = item.path("id").asString("");
                String anchor = previous;
                previous = id;
                if (id.equals(opener) || id.equals(answer)) continue;
                boolean selected = id.equals(commandStepId) && "commandExecution".equals(item.path("type").asString(""))
                        && CodexMessages.visible(item) && turnId.toString().equals(entry.path("turnId").asString(""));
                if (selected && entry.path("outputDeferred").asBoolean(false)) {
                    item = commandWithOutput(rpc, threadId, turnId, id, anchor);
                }
                var step = CodexMessages.finalAnswer(item)
                        ? CodexMessages.earlierAnswer(id, item.path("text").asString(""))
                        : CodexSteps.from(item, false, selected);
                if (step != null) CodexSteps.remember(steps, step);
            }
            String cursor = page.path("nextCursor").asString("");
            if (cursor.isBlank()) break;
            if (!cursors.add(cursor)) throw new IOException("Repeated item cursor");
            params.put("cursor", cursor);
        } while (true);
        return List.copyOf(steps.values());
    }

    // The client reserves thread/items/read for generated images. An exclusive
    // anchor lets us load just the selected command, even at a page boundary.
    private static JsonNode commandWithOutput(CodexQueries rpc, UUID thread, UUID turn, String id, String anchor)
            throws IOException, InterruptedException {
        var params = new HashMap<String, Object>(Map.of("threadId", thread.toString(), "turnId", turn.toString(),
                "limit", 1, "sortDirection", "asc", "deferImages", true, "deferOutput", Map.of("mcpToolCall", true)));
        if (anchor != null) params.put("cursor", Map.of("type", "item", "itemId", anchor));
        var rows = rpc.call("thread/items/list", params).path("data");
        var row = rows.path(0);
        var item = row.path("item");
        if (rows.size() != 1 || !turn.toString().equals(row.path("turnId").asString(""))
                || !id.equals(item.path("id").asString("")) || !"commandExecution".equals(item.path("type").asString(""))
                || !CodexMessages.visible(item) || row.path("outputDeferred").asBoolean(false))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到该条命令的输出");
        return item;
    }

    private List<Summary> threads(CodexQueries rpc, Set<String> active) throws IOException, InterruptedException {
        var result = new ArrayList<Summary>();
        var params = new HashMap<String, Object>(Map.of("currentAccountOnly", true, "modelProviders", List.of(), "limit", 100));
        if (codexHome != null) params.put("cwd", workspace.toString());
        for (var t : pages(rpc, "thread/list", params)) {
            if (!sharedThread(t) || codexHome != null && !workspace.toString().equals(t.path("cwd").asString("")))
                continue;
            result.add(summary(t, null, active));
        }
        return result;
    }

    private Summary summary(JsonNode t, UUID project, Set<String> active) {
        String title = t.path("name").asString("").strip();
        if (title.isEmpty()) title = CodexDesktopPrompt.previewTitle(t.path("preview").asString(""));
        if (t.path("forkedFromId").isString() && !title.startsWith("分支 · "))
            title = "分支 · " + title.lines().findFirst().filter(line -> !line.isBlank()).orElse("Codex 会话");
        String cwd = t.path("cwd").asString("");
        return new Summary(UUID.fromString(t.path("id").asString()),
                title.isEmpty() ? "Codex 会话" : title.substring(0, Math.min(title.length(), 100)),
                Instant.ofEpochSecond(t.path("updatedAt").asLong()), cwd, null, project,
                project == null && codexHome != null && !workspace.toString().equals(cwd),
                active.contains(t.path("id").asString()) || active(t), false,
                codexHome == null && t.path("summerWriterBusy").asBoolean(false), readState(t.path("readState")));
    }

    private static boolean active(JsonNode thread) {
        return "active".equals(thread.path("status").path("type").asString(""));
    }

    private static boolean sharedThread(JsonNode t) {
        if (t.path("ephemeral").asBoolean(false) || t.hasNonNull("parentThreadId")
                || t.hasNonNull("attachedToThreadId") || t.hasNonNull("agentRole") || t.hasNonNull("agentNickname"))
            return false;
        if (t.hasNonNull("threadSource") && !CONVERSATION_TYPES.contains(t.path("threadSource").asString("")))
            return false;

        // The creating client's name can differ even for ordinary interactive conversations.
        // Only fall back to known client names for older responses without a source.
        if (!t.hasNonNull("source")) {
            String originator = t.path("originator").asString("");
            return "Codex Desktop".equals(originator) || "summer_development".equals(originator);
        }
        return INTERACTIVE_SOURCES.contains(t.path("source").asString(""));
    }

    private static List<JsonNode> pages(CodexQueries rpc, String method, Map<String,Object> fields)
            throws IOException, InterruptedException {
        var rows = new ArrayList<JsonNode>();
        var params = new HashMap<>(fields);
        var seen = new HashSet<String>();
        while (true) {
            var page = rpc.call(method, params);
            if (!page.path("data").isArray()) throw new IOException("Invalid history page");
            for (var row : page.path("data")) {
                if ("thread/list".equals(method) && row instanceof ObjectNode thread) {
                    var receipt = page.path("readStates").get(thread.path("id").asString(""));
                    if (receipt != null) thread.set("readState", receipt);
                }
                rows.add(row);
            }
            String cursor = page.path("nextCursor").asString(null);
            if (cursor == null || cursor.isEmpty()) return rows;
            if (!seen.add(cursor)) throw new IOException("Repeated history cursor");
            params.put("cursor", cursor);
        }
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "暂时无法读取 Codex 客户端会话，请刷新重试");
    }
}
