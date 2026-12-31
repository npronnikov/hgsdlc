/**
 * API-граница кластера runtime/run-detail. Все apiRequest живут здесь — в UI/hooks
 * прямого apiRequest нет (машинная граница ui→api).
 *
 * Перенесено из frontend/src/components/run/NodeDetailPanel.jsx (5 apiRequest-вызовов):
 *   - GET  /runs/<runId>/nodes/<execId>/log?offset=...         (poll log)
 *   - GET  /runs/<runId>/audit/query?nodeExecutionId=...        (rendered_prompt)
 *   - GET  /skills/<id>/versions/<v>/files                      (skill files list)
 *   - POST /skills/<id>/versions/<v>/files/content              (skill file content)
 *   - POST /runs/<runId>/publish/retry                          (retry publish)
 *   - POST /runs/<runId>/recover                                (recover crashed run)
 *   - GET  /runs/<runId>/artifacts                              (node artifacts list)
 *   - GET  /runs/<runId>/artifacts/<versionId>/content          (artifact content)
 *   - GET  /runs/<runId>/audit/query?cursor=...                 (audit query в AuditTab)
 */

import { apiRequest, apiRequestBlobResponse } from '@shared/index';
import type {
  AiExecutionDetails,
  AuditQueryResponse,
  LoadedSkill,
  NodeArtifact,
  ParsedSkillRef,
} from '../model/types';

// ───────── GET: node execution log (polling) ─────────

export interface NodeExecutionLogResponse {
  content: string;
  fileId?: string | null;
  hasStderr?: boolean;
  from?: number;
  complete?: boolean;
  oversizedEvent?: boolean;
  size?: number;
  offset: number;
  running: boolean;
}

export type NodeLogSource = 'stdout' | 'stderr';

export async function fetchNodeExecutionLog(
  runId: string,
  nodeExecutionId: string,
  offset: number,
  source: NodeLogSource,
  signal: AbortSignal,
  onBlock: (block: NodeExecutionLogResponse) => void,
): Promise<NodeExecutionLogResponse> {
  const path = `/runs/${runId}/nodes/${nodeExecutionId}/log?offset=${offset}&source=${source}`;

  let response: Response;
  try {
    response = await apiRequestBlobResponse(path + '&stream=true', { signal });
  } catch (error) {
    // A missing attempt (404), a denied read and a partial stream must never
    // cause a second request through the legacy endpoint.
    if (!signal.aborted && error && typeof error === 'object' && 'status' in error && error.status === 501) {
      const legacy = await apiRequest<NodeExecutionLogResponse>(path, { signal });
      return { ...legacy, hasStderr: true };
    }
    throw error;
  }
  if (!response.headers.get('content-type')?.includes('application/x-ndjson')) {
    // Older servers ignore the stream parameter and return the JSON envelope.
    const legacy = (await response.json()).data;
    // A JSON response has no sibling metadata. Keep stderr selectable on older servers.
    return { ...legacy, hasStderr: true };
  }
  if (!response.body) throw new Error('Missing log stream');
  const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
  const initialOffset = offset;
  let pending = '';
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) throw new Error('Incomplete log stream');
      const lines = (pending + value).split('\n');
      pending = lines.pop() ?? '';
      for (const line of lines) {
        const frame: NodeExecutionLogResponse & { type: string } = JSON.parse(line);
        if (!Number.isSafeInteger(frame.offset) || frame.offset < 0 || typeof frame.content !== 'string'
            || typeof frame.running !== 'boolean') throw new Error('Invalid log frame');
        if (frame.from !== undefined) {
          if (!Number.isSafeInteger(frame.from) || frame.from < 0 || (frame.from !== offset && offset !== initialOffset)) {
            throw new Error('Invalid log start');
          }
          offset = frame.from;
        }
        if (frame.type === 'end') {
          if (frame.offset !== offset || (frame.complete && (frame.running || frame.offset !== frame.size))) {
            throw new Error('Invalid log end');
          }
          return frame;
        }
        if (frame.type !== 'data' || frame.offset <= offset) throw new Error('Invalid log frame');
        onBlock(frame);
        offset = frame.offset;
      }
    }
  } finally {
    await reader.cancel();
  }
}

// ───────── GET: AI execution details (rendered prompt + skill refs) ─────────

export function fetchAiExecutionDetails(
  runId: string,
  nodeExecutionId: string,
  signal?: AbortSignal,
): Promise<AiExecutionDetails> {
  const params = new URLSearchParams({
    nodeExecutionId: String(nodeExecutionId),
    eventType: 'prompt_package_built',
    limit: '1',
  });
  return apiRequest<{ events?: Array<{ payload?: Record<string, unknown> }> }>(
    `/runs/${runId}/audit/query?${params.toString()}`,
    signal ? { signal } : undefined,
  ).then((data) => {
    const events = Array.isArray(data?.events) ? data.events : [];
    const payload = events[0]?.payload || {};
    const prompt = String(payload?.rendered_prompt || '');
    const refs = Array.isArray(payload?.skill_refs)
      ? payload.skill_refs.map((value) => String(value || '').trim()).filter(Boolean)
      : [];
    const subagentRefs = Array.isArray(payload?.subagent_refs)
      ? payload.subagent_refs.map((value) => String(value || '').trim()).filter(Boolean)
      : [];
    return { renderedPrompt: prompt, skillRefs: refs, subagentRefs };
  });
}

// ───────── GET/POST: skill files content (lazy load per skill ref) ─────────

interface SkillFile {
  path?: string;
}

interface SkillContentResponse {
  text_content?: string;
}

export async function loadSkillContent(parsed: ParsedSkillRef, signal?: AbortSignal): Promise<LoadedSkill> {
  const encodedSkillId = encodeURIComponent(parsed.skillId);
  const encodedVersion = encodeURIComponent(parsed.version);
  try {
    const files = await apiRequest<SkillFile[]>(
      `/skills/${encodedSkillId}/versions/${encodedVersion}/files`,
      signal ? { signal } : undefined,
    );
    const availableFiles = Array.isArray(files) ? files : [];
    const preferredFile = availableFiles.find((file) => file?.path === 'SKILL.md') || availableFiles[0];
    const selectedPath = preferredFile?.path || 'SKILL.md';
    const contentResponse = await apiRequest<SkillContentResponse>(
      `/skills/${encodedSkillId}/versions/${encodedVersion}/files/content`,
      { method: 'POST', body: { path: selectedPath }, ...(signal ? { signal } : {}) },
    );
    return {
      ref: parsed.ref,
      path: selectedPath,
      textContent: String(contentResponse?.text_content || ''),
      error: '',
    };
  } catch (error) {
    return {
      ref: parsed.ref,
      path: null,
      textContent: '',
      error: (error as Error)?.message || 'Failed to load skill content',
    };
  }
}

// ───────── POST: publish retry / run recover ─────────
// Делегировано в lib/runTransports (общие POST-мутации с run-console/api).
export {
  retryPublish, recoverRun, createFailureSnapshot,
} from '@domains/runtime/lib';

// ───────── GET: PR-group live state ─────────
// Живое состояние PR-группы (merged/closed из SCM) — поллинг статуса awaiting_merge.
export { fetchPrStates } from '@domains/runtime/lib';

// ───────── GET: node artifacts list + content ─────────

export interface GateArtifactRequest {
  gateId: string;
  artifactVersionId: string;
  gateVersion: number;
  filename: string;
  sizeBytes: number;
}

const BLOB_LIMIT_BYTES = 64 * 1024 * 1024;

type SnapshotPicker = (options: { suggestedName: string }) => Promise<FileSystemFileHandle>;

/** Use a user-initiated file picker when possible. A fallback download never buffers more than 64 MiB. */
export async function downloadGateArtifact(
  file: GateArtifactRequest,
  signal: AbortSignal,
): Promise<void> {
  const { gateId, artifactVersionId, gateVersion, filename, sizeBytes } = file;
  const picker = (window as Window & { showSaveFilePicker?: SnapshotPicker }).showSaveFilePicker;
  if (!picker && sizeBytes > BLOB_LIMIT_BYTES) throw new RangeError('Artifact too large');
  const handle = picker ? await picker.call(window, { suggestedName: filename }) : null;
  signal.throwIfAborted();

  const path = `/gates/${encodeURIComponent(gateId)}/artifacts/${encodeURIComponent(artifactVersionId)}/download`
    + `?expected_gate_version=${gateVersion}`;
  const response = await apiRequestBlobResponse(path, { signal, cache: 'no-store' });
  const reader = response.body?.getReader();
  if (!reader) throw new Error('Artifact stream unavailable');

  let output: FileSystemWritableFileStream | undefined;
  const chunks: BlobPart[] = [];
  let received = 0;
  try {
    const length = response.headers.get('content-length');
    if (response.status !== 200 || !response.headers.get('content-type')?.startsWith('application/octet-stream')
        || length === null || Number(length) !== sizeBytes) {
      throw new Error('Invalid artifact response');
    }
    output = await handle?.createWritable();
    while (true) {
      signal.throwIfAborted();
      const { done, value } = await reader.read();
      if (done) break;
      received += value.byteLength;
      if (received > sizeBytes) throw new Error('Invalid artifact length');
      if (output) {
        await output.write(value);
      } else {
        if (received > BLOB_LIMIT_BYTES) throw new RangeError('Artifact too large');
        chunks.push(new Uint8Array(value));
      }
    }
    signal.throwIfAborted();
    if (received !== sizeBytes) throw new Error('Incomplete artifact');
    if (output) {
      await output.close();
      return;
    }
  } catch (error) {
    await reader.cancel().catch(() => undefined);
    await output?.abort().catch(() => undefined);
    throw error;
  } finally {
    reader.releaseLock();
  }

  const url = URL.createObjectURL(new Blob(chunks, { type: 'application/octet-stream' }));
  const link = document.createElement('a');
  try {
    link.href = url;
    link.download = filename;
    document.body.append(link);
    link.click();
  } finally {
    link.remove();
    window.setTimeout(() => URL.revokeObjectURL(url), 0);
  }
}

export function fetchNodeArtifacts(runId: string): Promise<NodeArtifact[]> {
  return apiRequest<NodeArtifact[]>(`/runs/${runId}/artifacts`);
}

export function fetchArtifactContent(
  runId: string,
  artifactVersionId: string,
): Promise<string> {
  return apiRequest<{ content?: string }>(
    `/runs/${runId}/artifacts/${artifactVersionId}/content`,
  ).then((response) => String(response?.content || ''));
}

// ───────── GET: audit query (AuditTab) ─────────

export interface AuditQueryParams {
  nodeExecutionId?: string;
  eventType?: string;
  actorType?: string;
  cursor?: string | null;
  limit?: number;
}

export function fetchAuditEvents(
  runId: string,
  params: AuditQueryParams,
  signal?: AbortSignal,
): Promise<AuditQueryResponse> {
  const search = new URLSearchParams();
  if (params.nodeExecutionId) search.set('nodeExecutionId', params.nodeExecutionId);
  if (params.eventType) search.set('eventType', params.eventType);
  if (params.actorType) search.set('actorType', params.actorType);
  if (params.cursor) search.set('cursor', String(params.cursor));
  search.set('limit', String(params.limit ?? 50));
  return apiRequest<AuditQueryResponse>(
    `/runs/${runId}/audit/query?${search.toString()}`,
    signal ? { signal } : undefined,
  );
}
