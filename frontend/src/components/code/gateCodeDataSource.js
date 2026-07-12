import { apiRequest } from '../../api/request.js';
import { encodeBase64 } from './base64.js';
import { isHumanForm } from '../HumanFormViewer.jsx';

function detectLanguage(path) {
  const p = String(path || '').toLowerCase();
  if (p.endsWith('.md') || p.endsWith('.markdown')) return 'markdown';
  if (p.endsWith('.yml') || p.endsWith('.yaml')) return 'yaml';
  if (p.endsWith('.json')) return 'json';
  if (p.endsWith('.js') || p.endsWith('.jsx')) return 'javascript';
  if (p.endsWith('.ts') || p.endsWith('.tsx')) return 'typescript';
  if (p.endsWith('.java')) return 'java';
  if (p.endsWith('.py')) return 'python';
  return 'plaintext';
}

function normalizeChange(change, repoAlias = '') {
  const alias = change?.repo_alias || repoAlias || '';
  const repoPath = String(change?.path || '').trim();
  const workspacePath = String(change?.workspace_path || '').trim()
    || (alias && repoPath ? `${alias}/${repoPath}` : repoPath);
  return {
    ...change,
    repo_alias: alias,
    repo_path: repoPath,
    path: workspacePath,
  };
}

function normalizeRepositoryGroups(data) {
  return (Array.isArray(data?.repositories) ? data.repositories : [])
    .map((repository) => ({
      alias: repository?.alias || '',
      changes: (Array.isArray(repository?.changes) ? repository.changes : [])
        .map((change) => normalizeChange(change, repository?.alias || '')),
      files_changed: repository?.files_changed || 0,
      added_lines: repository?.added_lines || 0,
      removed_lines: repository?.removed_lines || 0,
    }))
    .filter((repository) => repository.alias && repository.changes.length > 0);
}

/**
 * Data-source адаптер, привязывающий общий CodeChangesWorkbench к эндпоинтам гейта.
 * Гейт НЕ пишет на диск напрямую: вместо saveFile есть submitBuffer → submit-input.
 *
 * @param {string} gateId
 * @param {{ reviewHeadSha?: string, runId?: string, artifacts?: Array<{key?: string, path: string}> }} [opts] дополнительный SHA для
 *   takeover-диффа и runId для доступа к raw-байтам файлов workspace рана.
 */
export function createGateCodeDataSource(gateId, opts = {}) {
  const { reviewHeadSha, runId, artifacts = [] } = opts;
  return {
    fullTree: false,

    loadChanges() {
      return apiRequest(`/gates/${gateId}/changes`).then((data) => {
        const summary = data.git_summary || {};
        const repositories = normalizeRepositoryGroups(data);
        const baseChanges = Array.isArray(data.git_changes)
          ? data.git_changes.map((change) => normalizeChange(change))
          : repositories.flatMap((repository) => repository.changes);
        const runChanges = Array.isArray(data.run_scope_changes) ? data.run_scope_changes : [];
        const byPath = new Map(baseChanges.map((change) => [change.path, change]));
        for (const artifact of artifacts) {
          const path = String(artifact?.path || '').trim();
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
        return {
          changes: Array.from(byPath.values()),
          repositories,
          run_changes: runChanges
            .map((change) => {
              const path = String(change?.path || '').trim();
              if (!path) return null;
              const displayPath = path.startsWith('.hgsdlc/') ? path : `.hgsdlc/${path}`;
              return {
                path: displayPath,
                status: change.status || 'present',
                added: 0,
                removed: 0,
                is_binary: false,
                is_run_scope: true,
                size_bytes: change.size_bytes,
                checksum: change.checksum || '',
              };
            })
            .filter(Boolean),
          files_changed: summary.files_changed || 0,
          added: summary.added_lines || 0,
          removed: summary.removed_lines || 0,
          diff_base: data.review_base_head_sha || '',
          truncated: !!data.truncated,
          // гейт-специфичные расширения контракта (потребляются HumanGatePanel):
          focusFilePath: data.focus_file_path || '',
          reviewBaseHeadSha: data.review_base_head_sha || '',
          reviewHeadSha: data.review_head_sha || '',
          statusLabel: summary.status_label || data.status_label || '',
        };
      });
    },

    loadDiff(path) {
      const params = new URLSearchParams({ path });
      if (reviewHeadSha) {
        params.set('review_head_sha', reviewHeadSha);
      }
      return apiRequest(`/gates/${gateId}/diff?${params.toString()}`).then((data) => ({
        patch: data.patch || '',
        original_content: data.original_content || '',
        modified_content: data.modified_content || '',
        is_binary: !!data.is_binary,
        too_large: !!data.too_large,
        language: detectLanguage(path),
        // human-form артефакт распознаётся той же логикой, что и HumanFormViewer (isHumanForm),
        // чтобы FileEditorPane (при forms=true) отрисовал FormArtifactEditor вместо Monaco.
        isForm: !!isHumanForm(data.modified_content || ''),
      }));
    },

    // Гейт не имеет отдельного /file: source-режим показывает modified из диффа.
    loadFile(path) {
      return this.loadDiff(path).then((diff) => ({
        content: diff.modified_content,
        language: diff.language,
        is_binary: diff.is_binary,
        too_large: diff.too_large,
        isForm: diff.isForm,
      }));
    },

    // Raw-байты файла (изображения и т.п.) из workspace рана, который гейт ревьюит.
    // Гейт не имеет собственного /raw эндпоинта — берём напрямую из run-эндпоинта Фазы 2,
    // как и runCodeDataSource.loadRaw (apiRequest не умеет blob-ответы).
    loadRaw(path) {
      const token = localStorage.getItem('authToken');
      const headers = {};
      if (token) headers.Authorization = `Bearer ${token}`;
      return fetch(`/api/runs/${runId}/file/raw?path=${encodeURIComponent(path)}`, { headers })
        .then(async (response) => {
          if (!response.ok) {
            const message = await response.text();
            throw new Error(message || response.statusText);
          }
          return response.blob();
        });
    },

    // Буфер правок → submit-input. edits: [{ artifactKey, path, scope, content }].
    submitBuffer({ expectedGateVersion, comment, edits }) {
      return apiRequest(`/gates/${gateId}/submit-input`, {
        method: 'POST',
        body: JSON.stringify({
          expected_gate_version: expectedGateVersion,
          artifacts: (edits || []).map((edit) => ({
            artifact_key: edit.artifactKey,
            path: edit.path,
            scope: edit.scope || 'run',
            content_base64: encodeBase64(edit.content),
          })),
          comment: comment ?? '',
        }),
      });
    },
  };
}
