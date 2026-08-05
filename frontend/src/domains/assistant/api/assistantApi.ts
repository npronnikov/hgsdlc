import { apiRequest, streamAssistantChat, withIdempotencyKey } from '@shared/index';
import type { StreamAssistantEvent } from '@shared/index';
import { v4 as uuidv4 } from 'uuid';
import type { ChatModelsResponse } from '@domains/runtime/gate';
import type { ChatMessage } from '../model';

export interface AssistantReply {
  reply: string;
  /** ISO-8601 timestamp from the stub backend. */
  created_at: string;
}

/**
 * STUB mode (no gate context): POST /api/assistant/chat { message } -> { reply }.
 * The { status:'ok', data } envelope is unwrapped by apiRequest. This is the
 * fallback transport used on non-gate tabs.
 */
export async function sendAssistantMessage(
  message: string,
  signal?: AbortSignal,
): Promise<AssistantReply> {
  return apiRequest<AssistantReply>('/assistant/chat', {
    method: 'POST',
    body: { message },
    signal,
  });
}

/**
 * STUB mode (streaming): POST /api/assistant/chat/stream → application/x-ndjson.
 * Each line is a StreamAssistantEvent: {"type":"message","text"} (per ACP chunk),
 * {"type":"done","stopReason":"end_turn"} (once), or
 * {"type":"error","code","message"} (in-band failure). apiRequest cannot stream
 * (it awaits + unwraps the envelope), so this goes through the raw-fetch
 * streamAssistantChat helper. The non-stream sendAssistantMessage above stays as
 * a fallback path. Pass an AbortSignal to cancel (thread switch / stop button).
 */
export async function streamAssistantMessage(
  message: string,
  signal: AbortSignal,
  onEvent: (event: StreamAssistantEvent) => void,
): Promise<void> {
  return streamAssistantChat({
    url: '/api/assistant/chat/stream',
    body: { message },
    signal,
    onEvent,
  });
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
