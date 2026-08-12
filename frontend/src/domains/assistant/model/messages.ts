export type ChatRole = 'user' | 'assistant';

export interface ChatMessage {
  id: string;
  role: ChatRole;
  text: string;
}

// Shared by api + ui (lives here so ui needn't cross into api); updated_at is snake_case JSON.
export interface ConversationSummary {
  id: string;
  title: string | null;
  updated_at: string;
}
