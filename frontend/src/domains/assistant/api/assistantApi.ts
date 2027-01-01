import {
  apiRequest,
  streamAssistantChat,
  withIdempotencyKey,
  apiRequestBlobResponse,
  API_PREFIX,
} from '@shared/index';
import type { StreamAssistantEvent } from '@shared/index';
import { v4 as uuidv4 } from 'uuid';
import type { ChatModelsResponse } from '@domains/runtime/gate';
import type { ChatMessage, ContextItem, ConversationSummary, ConversationKind, ChatContext, ChatChange, DerivedPageContext } from '../model';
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
  created_at?: string;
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

async function fetchPage<T>(
  path: string,
  mapItem: (raw: unknown) => T,
  opts?: PageOptions,
): Promise<Page<T>> {
  const response = await apiRequestBlobResponse(appendPageParams(path, opts), { signal: opts?.signal, cache: 'no-store' });
  if (response.status === 204) return { items: [], nextCursor: null };
  const raw: unknown = await response.json();
  const headerCursor = response.headers.get(NEXT_CURSOR_HEADER);
  const page = toPage<T>(raw, mapItem);
  return { items: page.items, nextCursor: headerCursor ?? page.nextCursor };
}

const toChatMessage = (m: ConversationMessageDto): ChatMessage => ({
  id: m.id || uuidv4(),
  role: (m.role === 'user' ? 'user' : 'assistant') as ChatMessage['role'],
  createdAt: m.created_at,
  text: String(m.content ?? ''),
});

// Backend always emits kind (kindCode defaults to ASSISTANT); normalize defensively.
const withKind = (raw: unknown): ConversationSummary => {
  const r = raw as ConversationSummary;
  return { ...r, kind: (r?.kind === 'GATE' ? 'GATE' : 'ASSISTANT') as ConversationKind };
};

export async function listConversations(
  opts: PageOptions & { contextKey: string },
): Promise<Page<ConversationSummary>> {
  if (!opts.contextKey) throw new Error('Missing page key');
  return fetchPage<ConversationSummary>(
    '/assistant/conversations',
    (raw) => withKind(raw),
    opts,
  );
}

/** Creates or returns the only active chat for this user and page. */
export async function createConversation(
  contextKey: string,
  signal?: AbortSignal,
): Promise<ConversationCreated> {
  if (!contextKey) throw new Error('Missing page key');
  return apiRequest<ConversationCreated>('/assistant/conversations', {
    method: 'POST', headers: withIdempotencyKey(), body: { context_key: contextKey }, signal,
  });
}

export async function bindConversation(id: string, contextKey: string): Promise<void> {
  await apiRequest('/assistant/conversations/' + encodeURIComponent(id) + '/bind', {
    method: 'POST', headers: withIdempotencyKey(), body: { context_key: contextKey },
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

/** Both commands carry the expected conversation to guard against a reset in another tab. */
export async function deleteConversation(
  conversationId: string,
  gateId: string | null,
  signal?: AbortSignal,
): Promise<void> {
  const path = gateId ? `/gates/${encodeURIComponent(gateId)}/chat` : '/assistant/conversations';
  await apiRequest<void>(`${path}/${encodeURIComponent(conversationId)}`, {
    method: 'DELETE', headers: withIdempotencyKey(), signal,
  });
}

export function fetchConversationContext(conversationId: string, signal: AbortSignal) {
  return apiRequest<{ items: ContextItem[] }>(
    `/assistant/conversations/${encodeURIComponent(conversationId)}/context`, { signal, cache: 'no-store' },
  );
}

export function previewContext(context: ChatContext, gateId: string | null, signal: AbortSignal, selectedDiff = '') {
  return apiRequest<{ prompt: string }>(
    gateId ? `/gates/${encodeURIComponent(gateId)}/chat/preview` : '/assistant/context/preview',
    { method: 'POST', body: gateId ? { question: context.message, selected_diff: selectedDiff || undefined } : { ...context }, signal },
  );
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

// Gate chat always uses the caller's personal assistant session.
export function fetchGateChatModels(gateId: string, signal?: AbortSignal): Promise<ChatModelsResponse> {
  return apiRequest(`/gates/${encodeURIComponent(gateId)}/chat/models`, { signal });
}

export async function askGate(
  gateId: string,
  params: { question: string; model?: string; conversation_id?: string; selected_diff?: string },
  signal: AbortSignal,
): Promise<string> {
  const res = await apiRequest<{ answer: string }>(`/gates/${encodeURIComponent(gateId)}/ask`, {
    method: 'POST', headers: withIdempotencyKey(), body: params, signal,
  });
  return res.answer;
}

export async function fetchGateChat(gateId: string, signal: AbortSignal) {
  const response = await apiRequestBlobResponse(`/gates/${encodeURIComponent(gateId)}/chat`, { signal, cache: 'no-store' });
  const { items } = toPage<ConversationMessageDto & { conversation_id?: string }>(await response.json());
  return {
    id: response.headers.get('X-Conversation-Id') || items[0]?.conversation_id || null,
    readOnly: response.headers.get('X-Chat-Read-Only') === 'true',
    messages: items.map(toChatMessage),
    nextCursor: null,
  };
}
