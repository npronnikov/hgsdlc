import { apiRequest } from '../../api/request.js';
import { encodeBase64 } from './base64.js';

// human-form артефакт распознаётся по JSON с "kind":"human-form" (та же семантика,
// что и isHumanForm в HumanFormViewer). Помечаем viewData.isForm, чтобы FileEditorPane
// (при forms=true) отрисовал FormArtifactEditor вместо обычного Monaco.
function detectIsForm(content) {
  if (typeof content !== 'string' || !content) return false;
  try {
    const parsed = JSON.parse(content);
    return parsed?.kind === 'human-form';
  } catch {
    return false;
  }
}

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
 * @param {{ reviewHeadSha?: string }} [opts] дополнительный SHA для takeover-диффа.
 */
export function createGateCodeDataSource(gateId, opts = {}) {
  const { reviewHeadSha } = opts;
  return {
    fullTree: false,

    loadChanges() {
      return apiRequest(`/gates/${gateId}/changes`).then((data) => {
        const summary = data.git_summary || {};
        return {
          changes: data.git_changes || [],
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
        isForm: detectIsForm(data.modified_content || ''),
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
