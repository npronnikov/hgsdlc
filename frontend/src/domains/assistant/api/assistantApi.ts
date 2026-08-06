import { apiRequest, streamAssistantChat, withIdempotencyKey } from '@shared/index';
import type { StreamAssistantEvent } from '@shared/index';
import { v4 as uuidv4 } from 'uuid';
import type { ChatModelsResponse } from '@domains/runtime/gate';
import type { ChatMessage, ConversationSummary, ChatContext, ChatChange, DerivedPageContext } from '../model';

export type { ConversationSummary } from '../model';

export interface AssistantReply {
  reply: string;
  /** ISO-8601 timestamp from the backend. */
  created_at: string;
}

/** Newly-created conversation row — server returns just the id. */
export interface ConversationCreated {
  id: string;
}

interface ConversationMessageDto {
  id?: string;
  role: 'user' | 'agent' | string;
  content: string;
}

/**
 * Multi-thread switcher: list the user's conversations (owner-filtered server
 * side), newest-first by updated_at. The { status:'ok', data } envelope is
 * unwrapped by apiRequest.
 */
export async function listConversations(signal?: AbortSignal): Promise<ConversationSummary[]> {
  const rows = await apiRequest<ConversationSummary[]>('/assistant/conversations', { signal });
  return Array.isArray(rows) ? rows : [];
}

/** Create an empty conversation row; returns its id. Title is auto-derived
 *  server-side from the first user message. */
export async function createConversation(signal?: AbortSignal): Promise<ConversationCreated> {
  return apiRequest<ConversationCreated>('/assistant/conversations', {
    method: 'POST',
    signal,
  });
}

/**
 * Owner-checked persisted history for a conversation, oldest → newest. Maps the
 * server shape (role 'agent') onto the assistant ChatMessage (role 'assistant'),
 * mirroring fetchGateChat below.
 */
export async function fetchConversationMessages(
  conversationId: string,
  signal?: AbortSignal,
): Promise<ChatMessage[]> {
  const history = await apiRequest<ConversationMessageDto[]>(
    `/assistant/conversations/${encodeURIComponent(conversationId)}/messages`,
    { signal },
  );
  return (Array.isArray(history) ? history : []).map((m) => ({
    id: m.id || uuidv4(),
    role: (m.role === 'user' ? 'user' : 'assistant') as ChatMessage['role'],
    text: String(m.content ?? ''),
  }));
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

/**
 * NON-STREAM fallback: POST /api/assistant/conversations/{id}/chat { ChatContext }
 * -> { reply, created_at }. Kept as a fallback path; the hook streams by default.
 */
export async function sendAssistantMessage(
  conversationId: string,
  context: ChatContext,
  signal?: AbortSignal,
): Promise<AssistantReply> {
  return apiRequest<AssistantReply>(
    `/assistant/conversations/${encodeURIComponent(conversationId)}/chat`,
    {
      method: 'POST',
      // ChatContext is a plain JSON DTO; cast satisfies apiRequest's
      // Record<string, unknown> body shape (interfaces lack an index signature).
      body: context as unknown as Record<string, unknown>,
      signal,
    },
  );
}

/**
 * STREAMING: POST /api/assistant/conversations/{id}/chat/stream → application/x-ndjson.
 * Each line is a StreamAssistantEvent: {"type":"message","text"} (per ACP chunk),
 * {"type":"done","stopReason":"end_turn"} (once), or
 * {"type":"error","code","message"} (in-band failure). apiRequest cannot stream
 * (it awaits + unwraps the envelope), so this goes through the raw-fetch
 * streamAssistantChat helper. Pass an AbortSignal to cancel (thread switch / stop).
 */
export async function streamAssistantMessage(
  conversationId: string,
  context: ChatContext,
  signal: AbortSignal,
  onEvent: (event: StreamAssistantEvent) => void,
): Promise<void> {
  return streamAssistantChat({
    url: `/api/assistant/conversations/${encodeURIComponent(conversationId)}/chat/stream`,
    body: context,
    signal,
    onEvent,
  });
}

/**
 * PURE: fold the URL-derived page context + user message into the flat DTO.
 * `changes` ships [] in v1 (no dirty-state bridge yet). mode is included only
 * when the page context provides one. No React import -> unit-testable.
 */
export function buildChatContext(
  message: string,
  pageCtx: DerivedPageContext,
  changes: ChatChange[] = [],
): ChatContext {
  return {
    message,
    ui: {
      screen: pageCtx.screen,
      route: pageCtx.route,
      ...(pageCtx.mode ? { mode: pageCtx.mode } : {}),
    },
    entity_ids: pageCtx.entity_ids,
    changes,
  };
}

// ───────── GATE mode (ask-agent parity) ─────────
// These wrap the SAME endpoints the in-page "Ask agent" drawer uses, so the
// global assistant behaves identically on gate tabs. Re-wrapped here (not
// deep-imported from gateApi) to keep the assistant domain self-contained and
// to map the gate message shape to the assistant's own at this boundary.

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

/** Resolve the current gate id for a run (used for detection on gate tabs). */
export async function fetchCurrentGateId(
  runId: string,
  signal?: AbortSignal,
): Promise<string | null> {
  try {
    const gate = await apiRequest<{ gate_id?: string } | null>(
      `/runs/${runId}/gates/current`,
      { signal },
    );
    return gate?.gate_id ?? null;
  } catch {
    return null;
  }
}
