/** Контракт /api/repo-chats (snake_case полей = JSON backend). */

export type RepoChatStatus = 'preparing' | 'ready' | 'failed' | 'closed';
export type RepoChatMode = 'plan' | 'edit';

export interface RepoChat {
  id: string;
  project_id: string;
  repository_alias: string;
  base_branch: string;
  base_head_sha: string | null;
  status: RepoChatStatus;
  error_message: string | null;
  title: string | null;
  created_at: string | null;
  updated_at: string | null;
  /** Агент сейчас выполняет ход (продолжается и без открытой страницы). */
  turn_active: boolean;
  /** Агент задал вопрос и ждёт ответа пользователя. */
  awaiting_answer: boolean;
}

export interface RepoChatMessage {
  id: string;
  role: 'user' | 'agent';
  mode: RepoChatMode | null;
  content: string;
  error: boolean;
  created_at: string | null;
}

export interface RepoChatChange {
  path: string;
  old_path: string | null;
  /** Буква git name-status: A, M, D, R, C, T. */
  status: string;
  additions: number | null;
  deletions: number | null;
}

export interface RepoChatModel {
  model_id: string;
  name: string | null;
  description: string | null;
}

export interface RepoChatModels {
  models: RepoChatModel[];
  current_model_id: string | null;
}

export interface CreateRepoChatPayload {
  project_id: string;
  repository_alias?: string;
  base_branch?: string;
  title?: string;
  initial_message?: SendRepoChatMessagePayload;
}

export interface SendRepoChatMessagePayload {
  message: string;
  mode: RepoChatMode;
  model?: string;
}

/** Вопрос агента к пользователю (инструмент ask_user_question). */
export interface RepoChatQuestion {
  header: string | null;
  question: string;
  multi_select: boolean;
  options: { label: string; description: string | null }[];
}

/** NDJSON-событие хода. */
export interface RepoChatStreamEvent {
  type: 'message' | 'tool_call' | 'tool_call_update' | 'question' | 'question_answered' | 'done' | 'error' | 'ping' | string;
  question_id?: string;
  questions?: RepoChatQuestion[];
  text?: string;
  id?: string;
  title?: string;
  kind?: string;
  status?: string;
  stop_reason?: string;
  code?: string;
  message?: string;
}

/** Ветки репозитория проекта для выбора базовой ветки. */
export interface RepoChatBranches {
  default_branch: string | null;
  branches: string[];
}

/** Проект для стартового окна: только нужные поля из /projects. */
export interface RepoChatProject {
  id: string;
  name?: string;
  status?: string;
  scm_provider_id?: string | null;
  repositories?: { alias?: string; repo_url?: string; default_branch?: string }[];
}
