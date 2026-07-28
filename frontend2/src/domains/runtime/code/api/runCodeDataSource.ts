import { apiRequest, apiRequestBlob } from '@shared/index';
import type {
  CodeChange,
  CodeChangesData,
  CodeTreeData,
  DataSourceAdapter,
  DiffResult,
  FileData,
  SaveFileResult,
} from '../model/types';

/**
 * Перенос frontend/src/components/code/runCodeDataSource.js.
 *
 * ФИКС AUTH-BYPASS: в v1 loadRaw звал сырой fetch() с ручным Bearer, без 401-logout.
 * Теперь использует apiRequestBlob — тот же Bearer, но при 401 диспатчит UNAUTHORIZED_EVENT
 * (разлогин). Никакого ручного localStorage.getItem('authToken') / fetch().
 */
// В мульти-репо backend отдаёт repo-relative `path` (src/Main.java) И alias-префиксный
// `workspace_path` (main/src/Main.java). Workspace-резолвер бэкенда в мульти-репо требует
// именно alias-префиксный путь — repo-relative даёт 400 (PATH_POLICY_VIOLATION), из-за чего
// контент файла не грузился и правый пейн висел на плейсхолдере. Поэтому рабочим путём для
// запросов делаем workspace_path (с фолбэком на alias/repoPath), а repo-relative сохраняем
// отдельно в `repo_path` — его ChangedFilesList использует для отображения без префикса.
// Зеркалирует gateCodeDataSource.normalizeChange.
function normalizeChange(change: Record<string, unknown> | undefined, repoAlias = ''): CodeChange {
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

function normalizeRepositoryGroups(data: { repositories?: unknown } | null | undefined) {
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

function normalizeChangesResponse(data: unknown): CodeChangesData {
  const d = (data ?? {}) as { repositories?: unknown; changes?: unknown };
  const repositories = normalizeRepositoryGroups(d);
  const changes = Array.isArray(d?.changes)
    ? d.changes.map((change) => normalizeChange(change as Record<string, unknown> | undefined))
    : repositories.flatMap((repository) => repository.changes);
  return { ...(d as CodeChangesData), changes, repositories };
}

/**
 * Data source adapter binding the shared CodeChangesWorkbench to the run-level
 * code editor endpoints.
 */
export function createRunCodeDataSource(runId: string): DataSourceAdapter {
  const enc = encodeURIComponent;
  return {
    fullTree: true,
    loadChanges() {
      return apiRequest<CodeChangesData>(`/runs/${runId}/changes`).then(normalizeChangesResponse);
    },
    loadTree(path?: string): Promise<CodeTreeData> {
      const query = path ? `?path=${enc(path)}` : '';
      return apiRequest<CodeTreeData>(`/runs/${runId}/tree${query}`);
    },
    loadDiff(path: string): Promise<DiffResult> {
      return apiRequest<DiffResult>(`/runs/${runId}/diff?path=${enc(path)}`);
    },
    loadFile(path: string): Promise<FileData> {
      return apiRequest<FileData>(`/runs/${runId}/file?path=${enc(path)}`);
    },
    loadRaw(path: string): Promise<Blob> {
      // apiRequestBlob несёт тот же Bearer, но при 401 диспатчит UNAUTHORIZED_EVENT.
      return apiRequestBlob(`/runs/${runId}/file/raw?path=${enc(path)}`);
    },
    saveFile(path: string, { content, baseHash }): Promise<SaveFileResult> {
      return apiRequest<SaveFileResult>(`/runs/${runId}/file?path=${enc(path)}`, {
        method: 'PUT',
        body: JSON.stringify({ content, base_hash: baseHash }),
      });
    },
  };
}
