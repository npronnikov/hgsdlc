import {
  apiRequest,
  streamAssistantChat,
  withIdempotencyKey,
  notifyUnauthorized,
  unauthorizedError,
  API_PREFIX,
  TOKEN_KEY,
} from '@shared/index';
import type { StreamAssistantEvent } from '@shared/index';
import { v4 as uuidv4 } from 'uuid';
import type { ChatModelsResponse } from '@domains/runtime/gate';
import type { ChatMessage, ConversationSummary, ConversationKind, ChatContext, ChatChange, DerivedPageContext } from '../model';
import { parseAssistantProposal, type AssistantProposal } from '../model';

export type { ConversationSummary, ConversationKind, AssistantProposal, AssistantProposalStatus } from '../model';

/** POST /assistant/conversations reply — full row incl. the page binding. */
export interface ConversationCreated {
  id: string;
  title: string | null;
  kind: ConversationKind;
  context_key: string | null;
  created_at: string;
  updated_at: string;
}

interface ConversationMessageDto {
  id?: string;
  role: 'user' | 'agent' | string;
  content: string;
}

// nextCursor is null at the end; backend carries it in the X-Next-Cursor header (body envelope as fallback).
export interface Page<T> {
  items: T[];
  nextCursor: string | null;
}

export interface PageOptions {
  /** Opaque cursor returned by the previous page; omit for the first page. */
  cursor?: string;
  /** Page size hint; the backend may clamp it. */
  limit?: number;
  /** Page-context binding (`run:{id}`, `gate:{id}`, …); listConversations filters by it. */
  contextKey?: string;
  signal?: AbortSignal;
}

interface PageEnvelope<T> {
  items?: T[];
  nextCursor?: string | null;
}

/** Header carrying the opaque next-page cursor (absent at the end). */
const NEXT_CURSOR_HEADER = 'X-Next-Cursor';

function appendPageParams(path: string, opts?: PageOptions): string {
  if (!opts?.cursor && opts?.limit == null && !opts?.contextKey) return path;
  const params = new URLSearchParams();
  if (opts.cursor) params.set('cursor', opts.cursor);
  if (opts.limit != null) params.set('limit', String(opts.limit));
  if (opts.contextKey) params.set('contextKey', opts.contextKey);
  return `${path}?${params.toString()}`;
}

// Unwrap the {status:'ok', data} advice envelope, then normalize bare array | {items, nextCursor}.
function toPage<T>(res: unknown, mapItem?: (raw: unknown) => T): Page<T> {
  const envelope = res as { status?: string; data?: unknown };
  const body =
    envelope && envelope.status === 'ok' && Object.prototype.hasOwnProperty.call(envelope, 'data')
      ? envelope.data
      : res;
  if (Array.isArray(body)) {
    return { items: mapItem ? body.map(mapItem) : (body as T[]), nextCursor: null };
  }
  const env = (body ?? {}) as PageEnvelope<T>;
  const items = Array.isArray(env.items) ? env.items : [];
  return { items: mapItem ? items.map(mapItem) : items, nextCursor: env.nextCursor ?? null };
}

// Raw fetch — apiRequest hides headers, but X-Next-Cursor carries the pagination cursor.
async function fetchJsonWithHeaders(path: string, signal?: AbortSignal): Promise<Response> {
  const token = localStorage.getItem(TOKEN_KEY);
  const headers: Record<string, string> = {};
  if (token) headers.Authorization = `Bearer ${token}`;
  const response = await fetch(`${API_PREFIX}${path}`, { headers, signal });
  if (!response.ok) {
    if (response.status === 401) notifyUnauthorized(path);
    const contentType = response.headers.get('content-type') ?? '';
    if (contentType.includes('application/json')) {
      const payload = (await response.json()) as {
        status?: string;
        error?: { code?: string; message?: string };
      };
      if (payload?.status === 'error') {
        const code = payload.error?.code;
        const message = payload.error?.message || response.statusText;
        throw new Error(code ? `${code}: ${message}` : message);
      }
    }
    const text = await response.text();
    if (response.status === 401) throw unauthorizedError(text);
    throw new Error(text || response.statusText);
  }
  return response;
}

async function fetchPage<T>(
  path: string,
  mapItem: (raw: unknown) => T,
  opts?: PageOptions,
): Promise<Page<T>> {
  const response = await fetchJsonWithHeaders(appendPageParams(path, opts), opts?.signal);
  if (response.status === 204) return { items: [], nextCursor: null };
  const raw: unknown = await response.json();
  const headerCursor = response.headers.get(NEXT_CURSOR_HEADER);
  const page = toPage<T>(raw, mapItem);
  return { items: page.items, nextCursor: headerCursor ?? page.nextCursor };
}

const toChatMessage = (m: ConversationMessageDto): ChatMessage => ({
  id: m.id || uuidv4(),
  role: (m.role === 'user' ? 'user' : 'assistant') as ChatMessage['role'],
  text: String(m.content ?? ''),
});

// Backend always emits kind (kindCode defaults to ASSISTANT); normalize defensively.
const withKind = (raw: unknown): ConversationSummary => {
  const r = raw as ConversationSummary;
  return { ...r, kind: (r?.kind === 'GATE' ? 'GATE' : 'ASSISTANT') as ConversationKind };
};

export async function listConversations(
  opts?: PageOptions,
): Promise<Page<ConversationSummary>> {
  return fetchPage<ConversationSummary>(
    '/assistant/conversations',
    (raw) => withKind(raw),
    opts,
  );
}

/** Create an empty conversation row; title is auto-derived server-side from the
 *  first user message. contextKey binds the chat to a page; without it the body
 *  is omitted entirely (legacy callers POST bare). */
export async function createConversation(
  contextKey?: string,
  signal?: AbortSignal,
): Promise<ConversationCreated> {
  return apiRequest<ConversationCreated>('/assistant/conversations', {
    method: 'POST',
    headers: withIdempotencyKey(),
    ...(contextKey ? { body: { context_key: contextKey } } : {}),
    signal,
  });
}

// First page = newest N ascending; the cursor pages into the past (LC-3). Maps 'agent' → 'assistant'.
export async function fetchConversationMessages(
  conversationId: string,
  opts?: PageOptions,
): Promise<Page<ChatMessage>> {
  return fetchPage<ChatMessage>(
    `/assistant/conversations/${encodeURIComponent(conversationId)}/messages`,
    (raw) => toChatMessage(raw as ConversationMessageDto),
    opts,
  );
}

/** Owner-checked delete (cascades messages server side). 204 → null. */
export async function deleteConversation(
  conversationId: string,
  signal?: AbortSignal,
): Promise<void> {
  await apiRequest<void>(`/assistant/conversations/${encodeURIComponent(conversationId)}`, {
    method: 'DELETE',
    signal,
  });
}

/** Owner-checked rename; server returns the updated ConversationListItem. */
export async function renameConversation(
  conversationId: string,
  title: string,
  signal?: AbortSignal,
): Promise<ConversationSummary> {
  const res = await apiRequest<ConversationSummary>(
    `/assistant/conversations/${encodeURIComponent(conversationId)}/rename`,
    { method: 'POST', body: { title }, signal },
  );
  return withKind(res);
}

// Streams NDJSON via raw fetch (apiRequest can't stream); Idempotency-Key is per-click.
// Resolves false when the transport closed without a terminal {done}/{error}.
export async function streamAssistantMessage(
  conversationId: string,
  context: ChatContext,
  signal: AbortSignal,
  onEvent: (event: StreamAssistantEvent) => void,
): Promise<boolean> {
  return streamAssistantChat({
    url: `${API_PREFIX}/assistant/conversations/${encodeURIComponent(conversationId)}/chat/stream`,
    body: context,
    headers: withIdempotencyKey(),
    signal,
    onEvent,
  });
}

// ───────── Proposals (FEAT-1) ─────────

export function fetchAssistantCapabilities(signal: AbortSignal): Promise<{ proposals_enabled: boolean }> {
  return apiRequest('/assistant/capabilities', { signal });
}

/** Owner-scoped proposal list for a conversation (hydrates PENDING cards on thread switch). */
export async function fetchProposals(
  conversationId: string,
  signal?: AbortSignal,
): Promise<AssistantProposal[]> {
  const raw = await apiRequest<unknown[]>(
    `/assistant/proposals?conversationId=${encodeURIComponent(conversationId)}`,
    { signal },
  );
  return (Array.isArray(raw) ? raw : [])
    .map(parseAssistantProposal)
    .filter((p): p is AssistantProposal => p !== null);
}

/** Owner-wide PENDING list — rehydrates the store after a reload / SSE gap (no conversationId). */
export async function fetchPendingProposals(
  signal?: AbortSignal,
): Promise<AssistantProposal[]> {
  const raw = await apiRequest<unknown[]>('/assistant/proposals/pending', { signal });
  return (Array.isArray(raw) ? raw : [])
    .map(parseAssistantProposal)
    .filter((p): p is AssistantProposal => p !== null);
}

/** Accept/decline a proposal; only the owner may decide (404 otherwise), 409 when not PENDING. */
export async function decideAssistantProposal(
  proposalId: string,
  action: 'accept' | 'decline',
  signal?: AbortSignal,
): Promise<AssistantProposal | null> {
  const raw = await apiRequest<unknown>(
    `/assistant/proposals/${encodeURIComponent(proposalId)}/decide`,
    { method: 'POST', body: { action }, signal },
  );
  return parseAssistantProposal(raw);
}

export function buildChatContext(
  message: string,
  pageCtx: DerivedPageContext,
  changes: ChatChange[] = [],
  model?: string,
): ChatContext {
  return {
    message,
    ui: {
      screen: pageCtx.screen,
      route: pageCtx.route,
      ...(pageCtx.mode ? { mode: pageCtx.mode } : {}),
      ...(pageCtx.tab ? { tab: pageCtx.tab } : {}),
    },
    entity_ids: pageCtx.entity_ids,
    changes,
    ...(model ? { model } : {}),
  };
}

// ───────── CHAT mode (model selector) ─────────

/** Shared agent catalog (the same source as the settings page's default-model
 *  dropdown): preloads the selector at chat open, before a conversation is
 *  selected or its agent session has spawned. current_model_id is the platform
 *  default (default_coding_model), null when unset. */
export async function fetchAssistantChatModelCatalog(
  signal?: AbortSignal,
): Promise<ChatModelsResponse> {
  return apiRequest<ChatModelsResponse>('/assistant/chat/models', { signal });
}

/** Selector data for a conversation's agent session; empty until the session
 *  spawns (it spawns lazily on the first turn). */
export async function fetchAssistantChatModels(
  conversationId: string,
  signal?: AbortSignal,
): Promise<ChatModelsResponse> {
  return apiRequest<ChatModelsResponse>(
    `/assistant/conversations/${encodeURIComponent(conversationId)}/chat/models`,
    { signal },
  );
}

// ───────── GATE mode (ask-agent parity) ─────────
// Wraps the same endpoints as the in-page "Ask agent" drawer; re-wrapped here to
// keep the assistant domain self-contained and map the gate message shape.

/** Selector data: available models + sessions + the current defaults. */
export async function fetchGateChatModels(
  gateId: string,
  sessionId?: string,
  signal?: AbortSignal,
): Promise<ChatModelsResponse> {
  const suffix = sessionId ? `?session_id=${encodeURIComponent(sessionId)}` : '';
  return apiRequest<ChatModelsResponse>(`/gates/${gateId}/chat/models${suffix}`, { signal });
}

/** One turn against the run's agent session. Server persists both messages. */
export interface AskGateParams {
  question: string;
  model?: string;
  sessionId?: string;
}

export async function askGate(
  gateId: string,
  params: AskGateParams,
  signal?: AbortSignal,
): Promise<string> {
  const res = await apiRequest<{ answer: string }>(`/gates/${gateId}/ask`, {
    method: 'POST',
    headers: withIdempotencyKey(),
    body: {
      question: params.question,
      ...(params.model ? { model: params.model } : {}),
      ...(params.sessionId ? { session_id: params.sessionId } : {}),
    },
    signal,
  });
  return res.answer;
}

interface GateHistoryMessage {
  id?: string;
  role: 'user' | 'agent' | string;
  content: string;
}

/** Hydrate a gate's persisted chat, mapping gate shape -> assistant ChatMessage. */
export async function fetchGateChat(
  gateId: string,
  signal?: AbortSignal,
): Promise<ChatMessage[]> {
  const history = await apiRequest<GateHistoryMessage[]>(`/gates/${gateId}/chat`, { signal });
  return (Array.isArray(history) ? history : []).map((m) => ({
    id: m.id || uuidv4(),
    role: (m.role === 'user' ? 'user' : 'assistant') as ChatMessage['role'],
    text: String(m.content ?? ''),
  }));
}

/** Current gate id for a run; null = server confirmed no live gate. Errors
 *  propagate: a failed poll tick must not read as "gate closed". */
export async function fetchCurrentGateId(
  runId: string,
  signal?: AbortSignal,
): Promise<string | null> {
  const gate = await apiRequest<{ gate_id?: string; gate_kind?: string; can_open?: boolean } | null>(
    `/runs/${runId}/gates/current`,
    { signal },
  );
  return gate?.can_open === false || gate?.gate_kind === 'ai_clarification' ? null : gate?.gate_id ?? null;
}

/** Row of GET /runs/{runId}/gates; chat_* fields are null until the gate has
 *  a live (non-deleted) conversation. */
export interface RunGateSummary {
  can_open?: boolean;
  gate_id: string;
  node_id: string;
  gate_kind: string;
  status: string;
  chat_conversation_id: string | null;
  chat_title: string | null;
  run_id?: string;
  node_execution_id?: string;
  assignee_role?: string;
  opened_at?: string;
  closed_at?: string;
}

export async function fetchRunGates(
  runId: string,
  signal?: AbortSignal,
): Promise<RunGateSummary[]> {
  const gates = await apiRequest<unknown>(`/runs/${runId}/gates`, { signal });
  return Array.isArray(gates) ? (gates as RunGateSummary[]) : [];
}

