/**
 * API-граница кластера gate. Все POST-мутации идут через apiRequest с заголовком
 * идемпотентности (idempotencyHeader) — замена v1-uuidv4, раскиданной по UI в 9 местах.
 *
 * Сюда же вынесены GET run/gate/changes/chat/chat-models — ранее тоже дублировались в useGate.
 * В UI/hooks НИКАКИХ apiRequest напрямую (машинная граница ui→api): только gateApi.
 */

import { apiRequest, withIdempotencyKey } from '@shared/index';
import { buildSubmitInputPayload } from '@domains/runtime/lib';
import type {
  InputGatePermissions,
  GateArtifact,
  Gate,
  GateChangesResponse,
  GateRun,
  ChatModelOption,
  ChatSessionOption,
  TakeoverCompletionMode,
  GateClarification,
  AnswerClarificationRequest,
  AnswerClarificationReceipt,
} from '../model/types';

import type { GateReviewComment, CreateGateReviewCommentRequest, GateReviewCommentSelection } from '../model/commentTypes';
import type { ReworkDiscussionSelection } from '../model/reworkComments';
import type { GateCommandStatus } from '../model/reviewTypes';
import type { GateReview, GateReviewState, StartGateReviewRequest, GateReviewDecisionRequest, GateActionReceipt } from '../model/reviewTypes';

// ───────── GET ─────────

export function loadRun(runId: string, signal?: AbortSignal): Promise<GateRun> {
  return signal ? apiRequest<GateRun>(`/runs/${runId}`, { signal }) : apiRequest<GateRun>(`/runs/${runId}`);
}

export function loadRunGates(runId: string, signal?: AbortSignal): Promise<Gate[]> {
  const path = `/runs/${runId}/gates`;
  return signal ? apiRequest<Gate[]>(path, { signal }) : apiRequest<Gate[]>(path);
}

export function loadGateClarification(gateId: string, signal?: AbortSignal): Promise<GateClarification> {
  return apiRequest<GateClarification>(`/gates/${gateId}/clarification`, { signal });
}

export function answerGateClarification(
  gateId: string,
  body: AnswerClarificationRequest,
): Promise<AnswerClarificationReceipt> {
  return apiRequest<AnswerClarificationReceipt>(`/gates/${gateId}/answer-clarification`, {
    method: 'POST',
    headers: { 'Idempotency-Key': body.request_id },
    body: JSON.stringify(body),
  });
}

export function loadGateReview(gateId: string, signal?: AbortSignal): Promise<GateReview> {
  return apiRequest<GateReview>(`/runtime/gates/${gateId}/review`, { signal });
}

export function startGateReview(gateId: string, body: StartGateReviewRequest): Promise<GateReviewState> {
  return apiRequest<GateReviewState>(`/runtime/gates/${gateId}/start-review`, {
    method: 'POST', headers: { 'Idempotency-Key': body.client_request_id }, body: JSON.stringify(body),
  });
}

export function submitGateReviewDecision(gateId: string, body: GateReviewDecisionRequest): Promise<GateReviewState | GateActionReceipt> {
  return apiRequest<GateReviewState>(`/runtime/gates/${gateId}/review-decision`, {
    method: 'POST', headers: { 'Idempotency-Key': body.client_request_id }, body: JSON.stringify(body),
  });
}

export function loadInputGatePermissions(gateId: string, signal?: AbortSignal): Promise<InputGatePermissions> {
  return apiRequest<InputGatePermissions>(`/runtime/gates/${gateId}/permissions`, { signal });
}

export function loadGateChanges(gateId: string, signal?: AbortSignal): Promise<GateChangesResponse> {
  return signal ? apiRequest<GateChangesResponse>(`/gates/${gateId}/changes`, { signal }) : apiRequest<GateChangesResponse>(`/gates/${gateId}/changes`);
}

export interface ChatModelsResponse {
  available_models?: ChatModelOption[];
  available_sessions?: ChatSessionOption[];
  current_model_id?: string;
  current_session_id?: string;
  dedicated_session?: boolean;
  [k: string]: unknown;
}

// ───────── POST ─────────

export interface ApproveRequest {
  expectedGateVersion: number | string;
  comment: string;
  reviewedArtifactVersionIds?: string[];
}

export function approveGate(gateId: string, params: ApproveRequest, requestId: string): Promise<GateActionReceipt> {
  return apiRequest(`/gates/${gateId}/approve`, {
    method: 'POST',
    headers: { 'Idempotency-Key': requestId },
    body: JSON.stringify({
      expected_gate_version: params.expectedGateVersion,
      comment: params.comment,
      reviewed_artifact_version_ids: params.reviewedArtifactVersionIds ?? [],
    }),
  });
}

export interface ReworkRequest extends Partial<ReworkDiscussionSelection> {
  expectedGateVersion: number | string;
  comment: string;
  instruction: string;
  keepChanges: boolean;
  sessionPolicy: string;
  reviewedArtifactVersionIds?: string[];
  reviewCommentsIncluded?: boolean;
}

export function reworkGate(gateId: string, params: ReworkRequest, requestId?: string): Promise<GateActionReceipt> {
  return apiRequest(`/gates/${gateId}/request-rework`, {
    method: 'POST',
    headers: requestId ? { 'Idempotency-Key': requestId } : withIdempotencyKey(),
    body: JSON.stringify({
      expected_gate_version: params.expectedGateVersion,
      comment: params.comment,
      instruction: params.instruction,
      keep_changes: params.keepChanges,
      session_policy: params.sessionPolicy,
      reviewed_artifact_version_ids: params.reviewedArtifactVersionIds ?? [],
      review_comments_included: params.reviewCommentsIncluded,
      expected_discussion_version: params.expectedDiscussionVersion,
      manual_instruction: params.manualInstruction,
      selected_message_ids: params.selectedMessageIds,
      selected_review_slot_ids: params.selectedReviewSlotIds,
    }),
  });
}

export function loadGateCommandStatus(gateId: string, commandId: string, signal?: AbortSignal): Promise<{
  gate_id: string;
  command_id: string;
  status: GateCommandStatus;
}> {
  return apiRequest(`/gates/${gateId}/commands/${commandId}`, { signal });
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
  completionMode: TakeoverCompletionMode;
}

export function takeoverEnd(gateId: string, params: TakeoverEndRequest): Promise<GateActionReceipt> {
  return apiRequest(`/gates/${gateId}/takeover/continue`, {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: JSON.stringify({
      expected_gate_version: params.expectedGateVersion,
      comment: params.comment,
      expected_remote_head_sha: params.expectedRemoteHeadSha,
      allow_unchanged_takeover: params.allowUnchangedTakeover,
      completion_mode: params.completionMode,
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

export function submitInput(gateId: string, params: SubmitInputRequest, requestId?: string): Promise<unknown> {
  return apiRequest(`/gates/${gateId}/submit-input`, {
    method: 'POST',
    headers: requestId ? { 'Idempotency-Key': requestId } : withIdempotencyKey(),
    body: JSON.stringify(buildSubmitInputPayload(params)),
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

interface GateReviewDiscussion {
  discussion_version?: string;
  confirmed_context_required?: boolean;
  deleted_message_ids?: string[];
  comments: GateReviewComment[];
}

export async function loadGateReviewComments(gateId: string, signal?: AbortSignal): Promise<GateReviewDiscussion> {
  const discussion = await apiRequest<GateReviewDiscussion | GateReviewComment[]>(`/runtime/gates/${gateId}/review-comments`, {
    signal,
    headers: { 'X-Include-Discussion-Version': 'true' },
  });
  return Array.isArray(discussion) ? { comments: discussion } : discussion;
}
export function confirmGateReviewCommentContext(gateId: string, selection: GateReviewCommentSelection,
  signal: AbortSignal): Promise<{ context_signature: string }> {
  return apiRequest(`/runtime/gates/${gateId}/review-comments/context`, {
    method: 'POST', signal, body: JSON.stringify(selection),
  });
}

export function createGateReviewComment(gateId: string, command: CreateGateReviewCommentRequest, requestId: string): Promise<GateReviewComment> {
  return apiRequest(`/runtime/gates/${gateId}/review-comments`, {
    method: 'POST', headers: { 'Idempotency-Key': requestId }, body: JSON.stringify(command),
  });
}

export function createGateReviewReply(gateId: string, rootId: string, command: { body: string; client_request_id: string }): Promise<import('../model/commentTypes').GateReviewReply> {
  return apiRequest(`/runtime/gates/${gateId}/review-comments/${rootId}/replies`, {
    method: 'POST', headers: { 'Idempotency-Key': command.client_request_id }, body: JSON.stringify(command),
  });
}

export function deleteGateReviewMessage(gateId: string, messageId: string): Promise<void> {
  return apiRequest(`/runtime/gates/${gateId}/review-comments/${messageId}`, { method: 'DELETE' });
}
