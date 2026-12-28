package com.abluepoint.summer.sample.development;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.abluepoint.summer.sample.resource.BusinessResourceAccess;
import com.abluepoint.summer.sample.runtimeconnection.LocalExecutionRuntimes;
import com.abluepoint.summer.sample.storage.FileStorageService;
import jakarta.persistence.EntityManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
class ExecutionProjectsTest {
    @Autowired PlatformTransactionManager transactions;
    @Autowired EntityManager entities;
    @Autowired JdbcTemplate db;

    private void assertNoProjectCode(ExecutionProjects.Project project) {
        var json = JsonMapper.builder().build().valueToTree(project);
        assertThat(json.has("businessCode")).isFalse();
        assertThat(json.path("id").asString()).isEqualTo(project.id().toString());
        assertThat(db.queryForObject("select count(*) from summer_number_issue where resource_id=?",
                Integer.class, project.id().toString())).isZero();
    }

    @Test
    void importsTheSameDesktopProjectOnceAndKeepsRuntimeScope(@TempDir Path tmp) throws Exception {
        var runtimeId = UUID.randomUUID();
        var owner = new AgentExecutionSessions.Owner("tenant", "alice");
        var root = tmp.toRealPath();
        var source = new CodexDesktopHistory.Source(UUID.randomUUID(), "历史", List.of(root.getParent().toString()));
        var mapping = new ExecutionProjects.ImportMapping(runtimeId, source.roots().getFirst(), "repo", "sync");
        var option = new LocalExecutionRuntimes.Option(runtimeId, "local", root.toString(), 1, "repo", "sync");
        var runtimes = mock(LocalExecutionRuntimes.class);
        when(runtimes.authorized("tenant", "alice")).thenReturn(java.util.Set.of(runtimeId));
        when(runtimes.choices("tenant", "alice")).thenReturn(List.of(option));
        var files = mock(FileStorageService.class);
        var repository = mock(FileStorageService.Repository.class);
        when(files.repository("repo")).thenReturn(repository);
        var service = new ExecutionProjects(entities, runtimes, mock(RemoteCodexChannel.class),
                mock(BusinessResourceAccess.class), files, transactions);
        var imported = service.importProject(owner, source, mapping, null);

        assertThat(service.importProject(owner, source, mapping, null)).isEqualTo(imported);
        assertThat(service.list(owner)).containsExactly(imported);
        assertNoProjectCode(imported);
        assertThat(imported.codexProjectId()).isEqualTo(source.id());
        assertThatThrownBy(() -> ExecutionProjects.directory(option, imported.localDirectory())).isInstanceOf(ResponseStatusException.class);
        var forged = new ExecutionProjects.ImportMapping(runtimeId, root.toString(), "repo", "sync");
        assertThatThrownBy(() -> service.importProject(owner, source, forged, null)).isInstanceOf(ResponseStatusException.class);
        var other = new AgentExecutionSessions.Owner("tenant", "other");
        assertThat(service.list(other)).isEmpty();
        var history = mock(CodexDesktopHistory.class);
        var sessions = new AgentExecutionSessions("tenant", root, null, false, "alice", history);
        assertThatThrownBy(() -> sessions.desktopHistory(other)).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(history);
        verify(repository).list("sync");
        verifyNoMoreInteractions(repository);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> service.remove(owner, imported.id(), 1));
    }

    @Test
    void archivesAndRestoresOnlyAnOwnedUnchangedMappingWithoutReopeningItsDirectories(@TempDir Path tmp) throws Exception {
        var owner = new AgentExecutionSessions.Owner("tenant", "alice");
        var other = new AgentExecutionSessions.Owner("tenant", "bob");
        var runtime = UUID.randomUUID();
        var id = UUID.randomUUID();
        String root = tmp.toRealPath().toString();
        var runtimes = mock(LocalExecutionRuntimes.class);
        when(runtimes.authorized("tenant", "alice")).thenReturn(java.util.Set.of(runtime));
        when(runtimes.choices("tenant", "alice")).thenReturn(List.of(
                new LocalExecutionRuntimes.Option(runtime, "test", root, 1, "repo", "sync")));
        var storage = mock(FileStorageService.class);
        var repository = mock(FileStorageService.Repository.class);
        when(storage.repository("repo")).thenReturn(repository);
        var service = new ExecutionProjects(entities, runtimes, mock(RemoteCodexChannel.class),
                mock(BusinessResourceAccess.class), storage, transactions);
        var original = new ExecutionProjects.Settings("离线项目", runtime, root, "repo", "sync", 0);
        assertThat(service.save(owner, id, original, null).archived()).isFalse();
        when(runtimes.choices("tenant", "alice")).thenReturn(List.of());
        var archive = new ExecutionProjects.Settings("离线项目", runtime, root, "repo", "sync", 1, true);
        var forged = new ExecutionProjects.Settings("离线项目", runtime, root, "repo", "other", 1, true);
        assertThatThrownBy(() -> service.save(other, id, archive, null)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> service.save(owner, id, forged, null)).hasMessageContaining("409");
        var archived = service.save(owner, id, archive, null);
        assertThat(archived.archived()).isTrue();
        assertThat(archived.version()).isEqualTo(2);
        assertThat(service.list(owner)).containsExactly(archived);
        assertThatThrownBy(archived::requireActive).hasMessageContaining("409");
        assertThatThrownBy(() -> service.save(owner, id, archive, null)).hasMessageContaining("409");
        var restore = new ExecutionProjects.Settings("离线项目", runtime, root, "repo", "sync", 2, false);
        when(runtimes.authorized("tenant", "alice")).thenReturn(java.util.Set.of());
        assertThatThrownBy(() -> service.save(owner, id, restore, null)).hasMessageContaining("403");
        var tx = new TransactionTemplate(transactions);
        assertThatThrownBy(() -> tx.executeWithoutResult(t -> service.remove(owner, id, 2))).hasMessageContaining("403");
        when(runtimes.authorized("tenant", "alice")).thenReturn(java.util.Set.of(runtime));
        var restored = service.save(owner, id, restore, null);
        assertThat(restored.requireActive().id()).isEqualTo(id);
        assertThat(restored.version()).isEqualTo(3);
        assertThat(service.get(owner, id)).isEqualTo(restored);
        tx.executeWithoutResult(t -> service.remove(owner, id, 3));
        assertThatThrownBy(() -> service.save(owner, id, restore, null)).hasMessageContaining("404");
        verify(repository).list("sync");
    }

    @Test
    void legacyChatsPreferThePrimaryProjectWhenRootsOverlap() {
        var first = new CodexDesktopHistory.Source(UUID.randomUUID(), "多个目录", List.of("/a", "/b", "/c"));
        var second = new CodexDesktopHistory.Source(UUID.randomUUID(), "独立目录", List.of("/b"));
        assertThat(CodexDesktopHistory.legacyRoots(List.of(first, second)))
                .containsEntry("/a", first.id()).containsEntry("/b", second.id()).containsEntry("/c", first.id());
    }

    @Test
    void storesOnlyMappingsAndIsolatesProjectOwners(@TempDir Path tmp) throws Exception {
        Path root = tmp.toRealPath();
        Path folder = Files.createDirectory(root.resolve("工作区"));
        Path source = Files.writeString(folder.resolve("source.txt"), "本地文件");
        UUID runtimeId = UUID.randomUUID();
        String repositoryId = UUID.randomUUID().toString();
        var runtimes = mock(LocalExecutionRuntimes.class);
        var storage = mock(FileStorageService.class);
        var repository = mock(FileStorageService.Repository.class);
        when(storage.repository(repositoryId)).thenReturn(repository);
        when(runtimes.authorized("tenant", "alice")).thenReturn(java.util.Set.of(runtimeId));
        when(runtimes.choices("tenant", "alice")).thenReturn(List.of(
                new LocalExecutionRuntimes.Option(runtimeId, "local", root.toString(), 1, repositoryId, "sync")));
        var service = new ExecutionProjects(entities, runtimes, mock(RemoteCodexChannel.class),
                mock(BusinessResourceAccess.class), storage, transactions);
        var owner = new AgentExecutionSessions.Owner("tenant", "alice");
        var settings = new ExecutionProjects.Settings("测试", runtimeId, folder.toString(), repositoryId, "sync", 0);
        var id = UUID.randomUUID();
        var saved = service.save(owner, id, settings, null);

        assertThat(saved.id()).isEqualTo(id);
        assertNoProjectCode(saved);
        assertThat(service.get(owner, id)).isEqualTo(saved);
        assertThat(service.save(owner, id, settings, null)).isEqualTo(saved);
        assertThat(service.list(owner)).containsExactly(saved);
        for (var other : List.of(new AgentExecutionSessions.Owner("tenant", "bob"),
                new AgentExecutionSessions.Owner("other", "alice"))) {
            assertThat(service.list(other)).isEmpty();
            assertThatThrownBy(() -> service.get(other, id)).isInstanceOf(ResponseStatusException.class);
            assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> service.remove(other, id, 1))).isInstanceOf(ResponseStatusException.class);
        }
        var differentFolder = new ExecutionProjects.Settings("测试", runtimeId, folder.toString(), repositoryId, "other", 1);
        assertThatThrownBy(() -> service.save(owner, id, differentFolder, null)).isInstanceOf(AccessDeniedException.class);
        var renamed = new ExecutionProjects.Settings("新名称", runtimeId, folder.toString(), repositoryId, "sync", 1);
        assertThat(service.save(owner, id, renamed, null).version()).isEqualTo(2);
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> service.remove(owner, id, 1))).isInstanceOf(ResponseStatusException.class);
        assertThat(service.get(owner, id).name()).isEqualTo("新名称");
        assertNoProjectCode(service.get(owner, id));
        new TransactionTemplate(transactions).executeWithoutResult(tx -> service.remove(owner, id, 2));
        assertThat(service.list(owner)).isEmpty();
        assertThat(source).hasContent("本地文件");
        verify(repository, times(3)).list("sync");
        verifyNoMoreInteractions(repository);
    }
}
