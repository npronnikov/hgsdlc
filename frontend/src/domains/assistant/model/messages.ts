export type ChatRole = 'user' | 'assistant';

export interface ChatMessage {
  id: string;
  role: ChatRole;
  text: string;
  createdAt?: string;
}

export interface ContextItem {
  prompt: string;
  answer: string | null;
  status: string;
  created_at: string;
  model?: string | null;
  details?: {
    files: string[];
    tools: string[];
    inputTokens: number | null;
    outputTokens: number | null;
  } | null;
}

// LC-3: pages grow into the past — an older page fetched by cursor must land
// BEFORE the cached thread, both halves staying ascending. Dedup by id guards
// against a cursor/server race re-delivering a boundary message.
export function prependOlderMessages(cached: ChatMessage[], olderPage: ChatMessage[]): ChatMessage[] {
  const seen = new Set(cached.map((m) => m.id));
  return [...olderPage.filter((m) => !seen.has(m.id)), ...cached];
}

// Backend wire token (AssistantController kindCode).
export type ConversationKind = 'ASSISTANT' | 'GATE';

// Shared by api + ui (lives here so ui needn't cross into api); updated_at is snake_case JSON.
export interface ConversationSummary {
  id: string;
  title: string | null;
  kind: ConversationKind;
  // Only a row with an exact page binding may open in the assistant.
  context_key?: string | null;
  updated_at: string;
  new_session_at?: string | null;
}
