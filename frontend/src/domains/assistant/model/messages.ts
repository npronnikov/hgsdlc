export type ChatRole = 'user' | 'assistant';

export interface ChatMessage {
  id: string;
  role: ChatRole;
  text: string;
}

/**
 * Multi-thread conversation row. Pure data shape shared by api (server DTO)
 * and ui (switcher). Lives in model so ui can import it without crossing the
 * ui→api boundary. updated_at is ISO-8601, matches the existing created_at
 * convention (Jackson @JsonProperty snake_case, see ChatResponse).
 */
export interface ConversationSummary {
  id: string;
  title: string | null;
  updated_at: string;
}
