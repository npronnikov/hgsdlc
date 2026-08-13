export type ChatRole = 'user' | 'assistant';

export interface ChatMessage {
  id: string;
  role: ChatRole;
  text: string;
}

// Backend wire token (AssistantController kindCode): ASSISTANT is a normal chat,
// GATE is a read-only gate chat surfaced in the same list.
export type ConversationKind = 'ASSISTANT' | 'GATE';

// Shared by api + ui (lives here so ui needn't cross into api); updated_at is snake_case JSON.
export interface ConversationSummary {
  id: string;
  title: string | null;
  kind: ConversationKind;
  updated_at: string;
}
