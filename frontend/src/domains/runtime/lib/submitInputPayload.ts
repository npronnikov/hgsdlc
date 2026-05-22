/**
 * Единый билдер тела POST /gates/:id/submit-input (контракт ранее дублировался
 * в gate/api/gateApi.submitInput и code/api/gateCodeDataSource.submitBuffer).
 */
import { encodeBase64 } from './base64';

export interface SubmitInputEditDraft {
  artifactKey?: string;
  path: string;
  scope?: string;
  content?: string;
}

export interface SubmitInputPayloadArgs {
  expectedGateVersion?: number | string;
  comment?: string | null;
  edits?: SubmitInputEditDraft[];
}

export function buildSubmitInputPayload({
  expectedGateVersion,
  comment,
  edits,
}: SubmitInputPayloadArgs) {
  // content кодируется в base64 (UTF-8 → btoa), НЕ отдаётся сырой строкой —
  // иначе бэкенд декодирует криво и gateKind не меняется (регрессия e2e/gate-human-input).
  return {
    expected_gate_version: expectedGateVersion,
    artifacts: (edits || []).map((edit) => ({
      artifact_key: edit.artifactKey,
      path: edit.path,
      scope: edit.scope || 'run',
      content_base64: encodeBase64(edit.content ?? ''),
    })),
    comment: comment ?? '',
  };
}
