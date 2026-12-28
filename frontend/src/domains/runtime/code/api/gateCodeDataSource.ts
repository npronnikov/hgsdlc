import { apiRequest, apiRequestBlob, detectLanguage, isHumanForm, withIdempotencyKey } from '@shared/index';
import type {
  CodeChange,
  CodeChangesData,
  DataSourceAdapter,
  DiffResult,
  FileData,
  ArtifactContext,
  SubmitBufferParams,
} from '../model/types';
import { buildSubmitInputPayload } from '@domains/runtime/lib';
import {
  normalizeChange,
  normalizeFocusFilePath,
  normalizeRepositoryGroups,
} from './codeChangeNormalize';

/**
 * Перенос frontend/src/components/code/gateCodeDataSource.js.
 *
 * ФИКС AUTH-BYPASS: в v1 loadRaw звал сырой fetch() с ручным Bearer, без 401-logout.
 * Гейт не имеет своего /raw эндпоинта — берёт из run-эндпоинта, теперь через apiRequestBlob
 * (401 → UNAUTHORIZED_EVENT). detectLanguage/isHumanForm приходят из @shared/index.
 */

export interface CreateGateCodeDataSourceOptions {
  /** Дополнительный SHA для takeover-диффа. */
  reviewHeadSha?: string;
  /** runId для доступа к raw-байтам файлов workspace рана. */
  runId?: string;
  /** Объявленные артефакты ноды (для edits-submit и artifact-маркеров). */
  artifacts?: Array<{ key?: string; path: string }>;
}

/**
 * Data-source адаптер, привязывающий общий CodeChangesWorkbench к эндпоинтам гейта.
 * Гейт НЕ пишет на диск напрямую: вместо saveFile есть submitBuffer → submit-input.
 */
export function createGateCodeDataSource(
  gateId: string,
  opts: CreateGateCodeDataSourceOptions = {},
): DataSourceAdapter {
  const { reviewHeadSha, runId, artifacts = [] } = opts;
  return {
    sourceKey: `gate:${gateId}`,
    fullTree: false,

    loadChanges(): Promise<CodeChangesData> {
      return apiRequest<{ [k: string]: unknown }>(`/gates/${gateId}/changes`).then((dataRaw) => {
        const data = (dataRaw ?? {}) as Record<string, unknown>;
        const summary = (data.git_summary ?? {}) as Record<string, unknown>;
        const repositories = normalizeRepositoryGroups(data as { repositories?: unknown });
        const baseChanges: CodeChange[] = Array.isArray(data.git_changes)
          ? (data.git_changes as Array<Record<string, unknown>>).map((change) =>
              normalizeChange(change),
            )
          : repositories.flatMap((repository) => repository.changes);
        const runChanges: Array<Record<string, unknown>> = Array.isArray(data.run_scope_changes)
          ? (data.run_scope_changes as Array<Record<string, unknown>>)
          : [];
        const byPath = new Map<string, CodeChange>(baseChanges.map((change) => [change.path, change]));
        for (const artifact of artifacts) {
          const path = String(artifact?.path ?? '').trim();
          if (!path || byPath.has(path)) {
            continue;
          }
          byPath.set(path, {
            path,
            status: 'artifact',
            added: 0,
            removed: 0,
            is_binary: false,
            is_artifact: true,
            artifact_key: artifact?.key || '',
          });
        }
        const normalizedChanges = Array.from(byPath.values());
        return {
          changes: normalizedChanges,
          repositories,
          run_changes: runChanges
            .map((changeRaw) => {
              const change = (changeRaw ?? {}) as Record<string, unknown>;
              const path = String(change?.path ?? '').trim();
              if (!path) return null;
              const displayPath = path.startsWith('.hgsdlc/') ? path : `.hgsdlc/${path}`;
              return {
                path: displayPath,
                status: (change.status as string) || 'present',
                added: 0,
                removed: 0,
                is_binary: false,
                is_run_scope: true,
                size_bytes: change.size_bytes as number | undefined,
                checksum: (change.checksum as string) || '',
              } as CodeChange;
            })
            .filter((c): c is CodeChange => c !== null),
          files_changed: (summary.files_changed as number) || 0,
          added: (summary.added_lines as number) || 0,
          removed: (summary.removed_lines as number) || 0,
          diff_base: (data.review_base_head_sha as string) || '',
          truncated: !!data.truncated,
          // гейт-специфичные расширения контракта (потребляются HumanGatePanel):
          focusFilePath: normalizeFocusFilePath(data.focus_file_path, normalizedChanges),
          reviewBaseHeadSha: (data.review_base_head_sha as string) || '',
          reviewHeadSha: (data.review_head_sha as string) || '',
          statusLabel: (summary.status_label as string) || (data.status_label as string) || '',
        };
      });
    },

    loadDiff(path: string): Promise<DiffResult> {
      const params = new URLSearchParams({ path });
      if (reviewHeadSha) {
        params.set('review_head_sha', reviewHeadSha);
      }
      return apiRequest<{ [k: string]: unknown }>(
        `/gates/${gateId}/diff?${params.toString()}`,
      ).then((dataRaw) => {
        const data = (dataRaw ?? {}) as Record<string, unknown>;
        const modified = (data.modified_content as string) || '';
        return {
          sourceKey: `gate:${gateId}`,
          artifact_context: data.artifact_context as ArtifactContext | null | undefined,
          repository_alias: data.repository_alias as string | null | undefined,
          file_path: data.file_path as string | null | undefined,
          base_sha: data.base_sha as string | null | undefined,
          head_sha: data.head_sha as string | null | undefined,
          is_working_tree: data.is_working_tree as boolean | undefined,
          patch: (data.patch as string) || '',
          original_content: (data.original_content as string) || '',
          modified_content: modified,
          is_binary: !!data.is_binary,
          too_large: !!data.too_large,
          deleted: !!data.is_deleted,
          language: detectLanguage(path),
          // human-form артефакт распознаётся той же логикой, что и HumanFormViewer (isHumanForm),
          // чтобы FileEditorPane (при forms=true) отрисовал FormArtifactEditor вместо Monaco.
          isForm: !!isHumanForm(modified),
        } as DiffResult;
      });
    },

    // Гейт не имеет отдельного /file: source-режим показывает modified из диффа.
    loadFile(path: string): Promise<FileData> {
      return this.loadDiff(path).then((diff) => ({
        ...diff,
        content: diff.modified_content,
        language: diff.language,
        is_binary: diff.is_binary,
        too_large: diff.too_large,
        deleted: diff.deleted,
        isForm: diff.isForm,
      }));
    },

    // Raw-байты файла (изображения и т.п.) из workspace рана, который гейт ревьюит.
    // Гейт не имеет собственного /raw эндпоинта — берём из run-эндпоинта через apiRequestBlob
    // (401 → UNAUTHORIZED_EVENT). Никакого ручного fetch/Bearer.
    loadRaw(path: string): Promise<Blob> {
      const id = runId;
      if (!id) {
        return Promise.reject(new Error('runId is required to load raw bytes'));
      }
      return apiRequestBlob(`/runs/${id}/file/raw?path=${encodeURIComponent(path)}`);
    },

    async loadRegisteredArtifactPaths(producer: ArtifactContext): Promise<readonly string[]> {
      if (!runId || !producer.producer_node_id || !producer.producer_attempt_no) return [];
      const prefix = `.hgsdlc/nodes/${producer.producer_node_id}/attempt-${producer.producer_attempt_no}/`;
      const artifacts = await apiRequest<{ path?: string; scope?: string; kind?: string; node_id?: string }[]>(`/runs/${runId}/artifacts`);
      return artifacts.flatMap(artifact => {
        if (artifact.scope !== 'run' || artifact.kind !== 'produced' || artifact.node_id !== producer.producer_node_id) return [];
        const normalized = artifact.path?.replace(/\\/g, '/') ?? '';
        const start = normalized.lastIndexOf(prefix);
        if (start < 0 || (start > 0 && normalized[start - 1] !== '/')) return [];
        return [normalized.slice(start)];
      });
    },

    // Буфер правок → submit-input. edits: [{ artifactKey, path, scope, content }].
    submitBuffer({ expectedGateVersion, comment, edits }: SubmitBufferParams): Promise<unknown> {
      return apiRequest(`/gates/${gateId}/submit-input`, {
        method: 'POST',
        headers: withIdempotencyKey(),
        body: JSON.stringify(buildSubmitInputPayload({ expectedGateVersion, comment, edits })),
      });
    },
  };
}
