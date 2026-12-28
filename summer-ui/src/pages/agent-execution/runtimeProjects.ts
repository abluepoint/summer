import { api } from './api';
import newId from './newId';
import type { Project, ProjectRuntime } from './ProjectDialog';

export type Source = {
  id: string;
  name: string;
  roots: string[];
  runtimeId: string;
  directory?: boolean;
};

export type Mapping = Pick<
  Project,
  'runtimeId' | 'localDirectory' | 'repositoryId' | 'repositoryDirectory'
> & { projectId?: string; name?: string };

export function usesNativeDirectories(runtime: ProjectRuntime) {
  return runtime.capabilities?.desktopHistory === false;
}

// Include only fields needed for discovery. Socket snapshots recreate the runtime
// objects even when only a conversation changed.
export function catalogKey(runtimes: ProjectRuntime[], filter: string) {
  return JSON.stringify(
    runtimes
      .filter((item) => !filter || item.id === filter)
      .map((item) => ({
        id: item.id,
        native: usesNativeDirectories(item),
      }))
  );
}

export function directoryId(runtimeId: string, path: string) {
  return JSON.stringify([runtimeId, path]);
}

export async function runtimeProjects(
  base: string,
  runtime: { id: string; native?: boolean },
  signal: AbortSignal
): Promise<Source[]> {
  const { id: runtimeId } = runtime;
  if (!runtime.native) {
    const rows = await api<Omit<Source, 'runtimeId'>[]>(
      base +
        '/projects/codex' +
        (runtimeId ? '?runtimeId=' + encodeURIComponent(runtimeId) : ''),
      'get',
      undefined,
      signal
    );
    return rows.map((row) => ({ ...row, runtimeId }));
  }

  const paths = await api<string[]>(
    base +
      '/projects/folders?' +
      new URLSearchParams({ runtimeId, projectCatalog: 'true' }),
    'get',
    undefined,
    signal
  );
  return paths.map((path) => ({
    id: directoryId(runtimeId, path),
    runtimeId,
    name: path.split(/[/\\]/).pop() || path,
    directory: true,
    roots: [path],
  }));
}

export function initialMapping(
  source: Source,
  runtime: ProjectRuntime
): Mapping {
  return {
    runtimeId: runtime.id,
    localDirectory: source.roots[0],
    repositoryId: runtime.repositoryId || '',
    repositoryDirectory: runtime.repositoryDirectory || '',
    ...(source.directory && { projectId: newId(), name: source.name }),
  };
}

export function saveImportedProject(
  base: string,
  id: string,
  mapping: Mapping
) {
  const { projectId, name, ...settings } = mapping;
  // A directory has no Codex project or desktop thread identity. Use a stable
  // Summer project ID for retries of this selection.
  if (projectId) {
    return api<Project>(base + '/projects/' + projectId, 'put', {
      ...settings,
      name: name.trim(),
      version: 0,
    });
  }
  return api<Project>(
    base + '/projects/codex/' + encodeURIComponent(id),
    'put',
    settings
  );
}
