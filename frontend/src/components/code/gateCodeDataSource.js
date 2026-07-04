import { apiRequest } from '../../api/request.js';
import { encodeBase64 } from './base64.js';
import { isHumanForm } from '../HumanFormViewer.jsx';
import { matchesAnyEditablePath } from '../../utils/codeReview.js';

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

/**
 * Data-source адаптер, привязывающий общий CodeChangesWorkbench к эндпоинтам гейта.
 * Гейт НЕ пишет на диск напрямую: вместо saveFile есть submitBuffer → submit-input.
 *
 * @param {string} gateId
 * @param {{ reviewHeadSha?: string, runId?: string, artifacts?: Array<{key: string, path: string}> }} [opts]
 *   дополнительный SHA для takeover-диффа, runId для доступа к raw-байтам файлов workspace рана,
 *   и artifacts — редактируемые артефакты гейта, которые роутятся на /artifact/* вместо git.
 */
export function createGateCodeDataSource(gateId, opts = {}) {
  const { reviewHeadSha, runId, artifacts = [] } = opts;

  // path -> artifact key (суффикс-матч, как везде в гейте)
  const artifactKeyForPath = (path) => {
    const hit = artifacts.find((a) => a && a.path && matchesAnyEditablePath(path, [a.path]));
    return hit ? hit.key : null;
  };

  const loadArtifactDiff = (key) =>
    apiRequest(`/gates/${gateId}/artifact/diff?key=${encodeURIComponent(key)}`).then((data) => ({
      patch: '',
      original_content: data.original_content || '',
      modified_content: data.modified_content || '',
      is_binary: !!data.is_binary,
      too_large: !!data.too_large,
      language: detectLanguage(''),
      isForm: !!isHumanForm(data.modified_content || ''),
    }));

  return {
    fullTree: false,

    loadChanges() {
      return apiRequest(`/gates/${gateId}/changes`).then((data) => {
        const summary = data.git_summary || {};
        const gitChanges = data.git_changes || [];
        const seen = new Set(gitChanges.map((c) => c.path));
        // пометить git-changes, совпавшие с артефактом
        const merged = gitChanges.map((c) => (
          artifactKeyForPath(c.path) ? { ...c, is_artifact: true } : c
        ));
        // добавить артефакты, которых нет в git-changes (run-scoped) отдельной строкой
        for (const a of artifacts) {
          if (!a || !a.path) continue;
          const already = merged.some((c) => matchesAnyEditablePath(c.path, [a.path]));
          if (!already && !seen.has(a.path)) {
            merged.push({ path: a.path, status: 'modified', added: 0, removed: 0, is_binary: false, is_artifact: true });
          }
        }
        return {
          changes: merged,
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
      const key = artifactKeyForPath(path);
      if (key) {
        return loadArtifactDiff(key).then((d) => ({ ...d, language: detectLanguage(path) }));
      }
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

    // Гейт не имеет отдельного /file для git-диффов: source-режим показывает modified из диффа.
    // Для editable-артефактов есть отдельный /artifact/file эндпоинт (с hash для optimistic lock).
    loadFile(path) {
      const key = artifactKeyForPath(path);
      if (key) {
        return apiRequest(`/gates/${gateId}/artifact/file?key=${encodeURIComponent(key)}`).then((data) => ({
          content: data.content ?? '',
          hash: data.hash,
          language: data.language || detectLanguage(path),
          is_binary: !!data.is_binary,
          too_large: !!data.too_large,
          isForm: !!isHumanForm(data.content || ''),
        }));
      }
      return this.loadDiff(path).then((diff) => ({
        content: diff.modified_content,
        language: diff.language,
        is_binary: diff.is_binary,
        too_large: diff.too_large,
        isForm: diff.isForm,
      }));
    },

    // Raw-байты файла (изображения и т.п.). Для editable-артефактов — /artifact/raw гейта,
    // иначе — напрямую из run-эндпоинта Фазы 2, как и runCodeDataSource.loadRaw
    // (apiRequest не умеет blob-ответы).
    loadRaw(path) {
      const key = artifactKeyForPath(path);
      const token = localStorage.getItem('authToken');
      const headers = {};
      if (token) headers.Authorization = `Bearer ${token}`;
      const url = key
        ? `/api/gates/${gateId}/artifact/raw?key=${encodeURIComponent(key)}`
        : `/api/runs/${runId}/file/raw?path=${encodeURIComponent(path)}`;
      return fetch(url, { headers }).then(async (response) => {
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
