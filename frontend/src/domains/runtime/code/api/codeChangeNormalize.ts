import type { CodeChange, CodeRepositoryGroup } from '../model/types';

interface FocusPathChange {
  path?: string;
  workspace_path?: string;
  repo_path?: string;
  repo_alias?: string;
}

export function normalizeFocusFilePath(value: unknown, changes: FocusPathChange[]): string {
  const focusPath = String(value ?? '').trim();
  if (!focusPath) return '';
  for (const change of changes) {
    const path = String(change?.path ?? '').trim();
    const repoPath = String(change?.repo_path ?? path).trim();
    const alias = String(change?.repo_alias ?? '').trim();
    const workspacePath =
      String(change?.workspace_path ?? '').trim() ||
      (alias && repoPath ? `${alias}/${repoPath}` : path);
    if (focusPath === workspacePath || focusPath === path || focusPath === repoPath) {
      return workspacePath || path || focusPath;
    }
  }
  return focusPath;
}

// В мульти-репо backend отдаёт repo-relative `path` (src/Main.java) И alias-префиксный
// `workspace_path` (main/src/Main.java). Workspace-резолвер бэкенда в мульти-репо требует
// именно alias-префиксный путь — repo-relative даёт 400 (PATH_POLICY_VIOLATION), из-за чего
// контент файла не грузился и правый пейн висел на плейсхолдере. Поэтому рабочим путём для
// запросов делаем workspace_path (с фолбэком на alias/repoPath), а repo-relative сохраняем
// отдельно в `repo_path` — его ChangedFilesList использует для отображения без префикса.
export function normalizeChange(change: Record<string, unknown> | undefined, repoAlias = ''): CodeChange {
  const alias = (change?.repo_alias as string | undefined) || repoAlias || '';
  const repoPath = String(change?.path ?? '').trim();
  const workspacePath =
    String(change?.workspace_path ?? '').trim() ||
    (alias && repoPath ? `${alias}/${repoPath}` : repoPath);
  return {
    ...(change as CodeChange | undefined),
    repo_alias: alias,
    repo_path: repoPath,
    path: workspacePath,
  } as CodeChange;
}

export function normalizeRepositoryGroups(data: { repositories?: unknown } | null | undefined): CodeRepositoryGroup[] {
  const repositories = Array.isArray(data?.repositories) ? data!.repositories : [];
  return repositories
    .map((repositoryRaw) => {
      const repository = (repositoryRaw ?? {}) as Record<string, unknown>;
      const alias = (repository?.alias as string | undefined) || '';
      const changesRaw = Array.isArray(repository?.changes) ? repository!.changes : [];
      const changes = changesRaw.map((change) =>
        normalizeChange(change as Record<string, unknown> | undefined, alias),
      );
      return {
        alias,
        changes,
        files_changed: (repository?.files_changed as number | undefined) || 0,
        added_lines: (repository?.added_lines as number | undefined) || 0,
        removed_lines: (repository?.removed_lines as number | undefined) || 0,
      };
    })
    .filter((repository) => repository.alias && repository.changes.length > 0);
}
