/**
 * API-граница кластера gate. Все POST-мутации идут через apiRequest с заголовком
 * идемпотентности (idempotencyHeader) — замена v1-uuidv4, раскиданной по UI в 9 местах.
 *
 * Сюда же вынесены GET run/gate/changes/chat/chat-models — ранее тоже дублировались в useGate.
 * В UI/hooks НИКАКИХ apiRequest напрямую (машинная граница ui→api): только gateApi.
 */

import { apiRequest, withIdempotencyKey } from '@shared/index';
import { encodeBase64 } from '@domains/runtime/code';
import type {
  GateArtifact,
  Gate,
  GateChangesResponse,
  GateRun,
  ChatModelOption,
  ChatSessionOption,
  ChatMessage,
} from '../model/types';

// ───────── GET ─────────

export function loadRun(runId: string): Promise<GateRun> {
  return apiRequest<GateRun>(`/runs/${runId}`);
}

export function loadGate(gateId: string): Promise<Gate> {
  return apiRequest<Gate>(`/gates/${gateId}`);
}

export function loadGateChanges(gateId: string): Promise<GateChangesResponse> {
  return apiRequest<GateChangesResponse>(`/gates/${gateId}/changes`);
}

export function loadChatHistory(gateId: string): Promise<ChatMessage[]> {
  return apiRequest<ChatMessage[]>(`/gates/${gateId}/chat`);
}

export interface ChatModelsResponse {
  available_models?: ChatModelOption[];
  available_sessions?: ChatSessionOption[];
  current_model_id?: string;
  current_session_id?: string;
  [k: string]: unknown;
}

export function loadChatModels(gateId: string, sessionId = ''): Promise<ChatModelsResponse> {
  const suffix = sessionId ? `?session_id=${encodeURIComponent(sessionId)}` : '';
  return apiRequest<ChatModelsResponse>(`/gates/${gateId}/chat/models${suffix}`);
}

// ───────── POST ─────────

export interface ApproveRequest {
  expectedGateVersion: number | string;
  comment: string;
  reviewedArtifactVersionIds?: string[];
}

export function approveGate(gateId: string, params: ApproveRequest): Promise<unknown> {
  return apiRequest(`/gates/${gateId}/approve`, {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify({
      expected_gate_version: params.expectedGateVersion,
      comment: params.comment,
      reviewed_artifact_version_ids: params.reviewedArtifactVersionIds ?? [],
    }),
  });
}

export interface ReworkRequest {
  expectedGateVersion: number | string;
  comment: string;
  instruction: string;
  keepChanges: boolean;
  sessionPolicy: string;
  reviewedArtifactVersionIds?: string[];
}

export function reworkGate(gateId: string, params: ReworkRequest): Promise<unknown> {
  return apiRequest(`/gates/${gateId}/request-rework`, {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify({
      expected_gate_version: params.expectedGateVersion,
      comment: params.comment,
      instruction: params.instruction,
      keep_changes: params.keepChanges,
      session_policy: params.sessionPolicy,
      reviewed_artifact_version_ids: params.reviewedArtifactVersionIds ?? [],
    }),
  });
}

export interface TakeoverStartRequest {
  expectedGateVersion: number | string;
  comment: string | null;
  takeoverMode: string;
}

export function takeoverStart(gateId: string, params: TakeoverStartRequest): Promise<unknown> {
  return apiRequest(`/gates/${gateId}/takeover/start`, {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify({
      expected_gate_version: params.expectedGateVersion,
      comment: params.comment,
      takeover_mode: params.takeoverMode,
    }),
  });
}

export interface TakeoverEndRequest {
  expectedGateVersion: number | string;
  comment: string | null;
  expectedRemoteHeadSha: string | null;
  allowUnchangedTakeover: boolean;
}

export function takeoverEnd(gateId: string, params: TakeoverEndRequest): Promise<unknown> {
  return apiRequest(`/gates/${gateId}/takeover/continue`, {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify({
      expected_gate_version: params.expectedGateVersion,
      comment: params.comment,
      expected_remote_head_sha: params.expectedRemoteHeadSha,
      allow_unchanged_takeover: params.allowUnchangedTakeover,
    }),
  });
}

export interface AskAgentRequest {
  question: string;
  model?: string;
  sessionId?: string;
}

export interface AskAgentResponse {
  answer: string;
  [k: string]: unknown;
}

export function askAgent(gateId: string, params: AskAgentRequest): Promise<AskAgentResponse> {
  return apiRequest<AskAgentResponse>(`/gates/${gateId}/ask`, {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify({
      question: params.question,
      ...(params.model ? { model: params.model } : {}),
      ...(params.sessionId ? { session_id: params.sessionId } : {}),
    }),
  });
}

export interface SubmitInputEdit {
  artifactKey?: string;
  path: string;
  scope?: string;
  content: string;
}

export interface SubmitInputRequest {
  expectedGateVersion: number | string;
  comment: string;
  edits: SubmitInputEdit[];
}

export function submitInput(gateId: string, params: SubmitInputRequest): Promise<unknown> {
  return apiRequest(`/gates/${gateId}/submit-input`, {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify({
      expected_gate_version: params.expectedGateVersion,
      // Контракт 1:1 с v1 (gateCodeDataSource.submitBuffer): content кодируется в base64
      // (UTF-8 → btoa), НЕ отдаётся сырой строкой — иначе бэкенд декодирует криво и gateKind
      // не меняется (регрессия e2e/gate-human-input).
      artifacts: params.edits.map((edit) => ({
        artifact_key: edit.artifactKey,
        path: edit.path,
        scope: edit.scope || 'run',
        content_base64: encodeBase64(edit.content ?? ''),
      })),
      comment: params.comment ?? '',
    }),
  });
}

// ───────── Экстрактор артефактов ─────────

/** Достаёт из gate.payload.human_input_artifacts безопасно-типизированный массив. */
export function extractArtifacts(gate: Gate | null): GateArtifact[] {
  if (!gate?.payload) {
    return [];
  }
  const list = (gate.payload as { human_input_artifacts?: unknown }).human_input_artifacts;
  return Array.isArray(list) ? (list as GateArtifact[]) : [];
}
