package com.abluepoint.summer.sample.development;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class DynamicProjectFilesTest {
    private final UUID runtime = UUID.randomUUID();
    private final UUID source = UUID.randomUUID();
    private final Path workspace = Path.of("/work/projects");
    private final AgentExecutionSessions.Owner owner = new AgentExecutionSessions.Owner("tenant", "alice");
    private final CodexDesktopHistory history = mock(CodexDesktopHistory.class);
    private final ExecutionProjects saved = mock(ExecutionProjects.class);
    private final ExecutionRuntimeDirectory directory = mock(ExecutionRuntimeDirectory.class);

    private RemoteCodexChannel channel(String... ids) {
        return new RemoteCodexChannel(runtime.toString(), "tenant", "alice", workspace.toString(), List.of(), List.of(ids));
    }

    private CodexDesktopHistory.Source project(UUID id, String name) {
        return new CodexDesktopHistory.Source(id, name, List.of(workspace.resolve(name).toString()));
    }

    private AgentProjectLookup lookup() throws IOException {
        var link = channel("*");
        link.subscribe(UUID.randomUUID(), null);
        var codex = new CodexAppServerRuntime(workspace, List.of(), CodexAppServerRuntime.Sandbox.WORKSPACE_WRITE, link);
        when(directory.configured()).thenReturn(true);
        when(directory.choices("tenant", "alice")).thenReturn(List.of(
                new ExecutionRuntimeDirectory.Option(runtime, "Mac", workspace.toString(), 1)));
        var sessions = new AgentExecutionSessions("tenant", workspace, codex, true, "alice", history, directory);
        return new AgentProjectLookup(new AgentExecutionProfiles(owner, sessions, sessions), saved);
    }

    @Test void wildcardRetainsScopeAndLegacyListsRemainRestricted() {
        var sources = List.of(project(source, "a"), project(UUID.randomUUID(), "b"),
                new CodexDesktopHistory.Source(UUID.randomUUID(), "x", List.of("/work/projects2/x", "/work/projects/../x")));
        assertThat(channel().projects(sources)).isEmpty();
        assertThat(channel(source.toString()).projects(sources)).extracting(ExecutionProjects.Project::name).containsExactly("a");
        assertThat(channel("*").projects(sources)).extracting(ExecutionProjects.Project::name).containsExactly("a", "b");
    }

    @Test void followCodexRootsKeepsPrimaryDirectoryAndRequiresAnAuthorizedSource() {
        var link = new RemoteCodexChannel(runtime.toString(), "tenant", "alice", workspace.toString(),
                List.of("*"), List.of("*"));
        var primary = Path.of("/work/codex-workspace");
        var shared = workspace.resolve("summer");
        var item = new CodexDesktopHistory.Source(source, "codex-workspace", List.of(primary.toString(), shared.toString()));
        var music = new CodexDesktopHistory.Source(UUID.randomUUID(), "music", List.of("/work/music"));
        assertThat(link.projects(List.of(item, music))).extracting(ExecutionProjects.Project::localDirectory)
                .containsExactly(primary.toString(), "/work/music");
        assertThat(link.permitsWorkspace(link, primary, item)).isTrue();
        assertThat(link.permitsWorkspace(link, primary, null)).isFalse();
        assertThat(link.permitsWorkspace(link, primary, music)).isFalse();
        assertThat(link.permitsWorkspace(link, Path.of("/work/other"), item)).isFalse();
        var other = new RemoteCodexChannel(UUID.randomUUID().toString(), "tenant", "alice",
                workspace.toString(), List.of(), List.of("*"));
        assertThat(link.permitsWorkspace(other, primary, item)).isFalse();
        assertThat(other.permitsWorkspace(other, primary, item)).isFalse();
        assertThat(other.projects(List.of(item, music))).extracting(ExecutionProjects.Project::localDirectory)
                .containsExactly(shared.toString());
        var limited = new RemoteCodexChannel(runtime.toString(), "tenant", "alice", workspace.toString(),
                List.of("*"), List.of(source.toString()));
        assertThat(limited.projects(List.of(item, music))).extracting(ExecutionProjects.Project::name)
                .containsExactly("codex-workspace");
    }

    @Test void liveCatalogIncludesNewProjectsAndStopsResolvingRemovedOnes() throws IOException {
        var lookup = lookup();
        var first = project(source, "existing");
        var next = project(UUID.randomUUID(), "new");
        when(history.projects()).thenReturn(List.of(first)).thenReturn(List.of(first, next)).thenReturn(List.of(next));
        var ref = lookup.fileProject(owner, source);
        assertThat(ref.runtimeId()).isEqualTo(runtime);
        assertThat(ref.workspace()).isEqualTo(new ProjectFiles.Workspace("/work/projects/existing", true, source));
        assertThat(ref.codex()).isEqualTo(ProjectFiles.CodexSource.forDirectory(source, "/work/projects/existing", true));
        assertThat(lookup.fileProject(owner, next.id()).codex().id()).isEqualTo(next.id());
        assertThatThrownBy(() -> lookup.fileProject(owner, source)).isInstanceOf(ResponseStatusException.class);
        verify(history, times(3)).projects();
    }

    @Test void savedImportKeepsItsOwnIdentityAndCannotBeAccessedThroughItsRawId() throws IOException {
        var lookup = lookup();
        var id = UUID.randomUUID();
        var imported = new ExecutionProjects.Project(id, "a", runtime, "/work/projects/a", "repo", "folder", 1, source);
        when(saved.findOwned(owner, id)).thenReturn(imported);
        when(saved.list(owner)).thenReturn(List.of(imported));
        var ref = lookup.fileProject(owner, id);
        assertThat(ref.projectId()).isEqualTo(id);
        assertThat(ref.codex().id()).isEqualTo(source);
        verifyNoInteractions(history);
        when(history.projects()).thenReturn(List.of(project(source, "a")));
        assertThatThrownBy(() -> lookup.fileProject(owner, source)).isInstanceOf(ResponseStatusException.class);
    }

    @Test void savedProjectUsesItsOwnDirectoryWithoutASeparateCodexGrant() throws IOException {
        var lookup = lookup();
        var id = UUID.randomUUID();
        var manual = new ExecutionProjects.Project(id, "demo", runtime, "/work/projects/demo", "repo", "folder", 1);
        when(saved.findOwned(owner, id)).thenReturn(manual);
        assertThat(lookup.fileProject(owner, id).workspace())
                .isEqualTo(new ProjectFiles.Workspace("/work/projects/demo", true, null));
        verifyNoInteractions(history);
    }

    @Test void noDesktopAccessForSharedRuntimeUsersOrAfterRevocation() throws IOException {
        var lookup = lookup();
        var bob = new AgentExecutionSessions.Owner("tenant", "bob");
        var choices = directory.choices("tenant", "alice");
        when(directory.choices("tenant", "bob")).thenReturn(choices);
        assertThatThrownBy(() -> lookup.fileProject(bob, source)).isInstanceOf(ResponseStatusException.class);
        when(directory.choices("tenant", "alice")).thenReturn(List.of());
        assertThatThrownBy(() -> lookup.fileProject(owner, source)).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(history);
    }
}
