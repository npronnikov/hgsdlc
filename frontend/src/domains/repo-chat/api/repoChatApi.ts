/**
 * API-граница чата по репозиторию (/api/repo-chats). Все сетевые вызовы — здесь;
 * hooks зовут только эти функции.
 */

import {
  API_PREFIX,
  apiRequest,
  apiRequestBlob,
  fetchProjectsLookup,
  streamAssistantChat,
  type StreamAssistantEvent,
} from '@shared/index';
import type {
  CreateRepoChatPayload,
  RepoChat,
  RepoChatBranches,
  RepoChatChange,
  RepoChatMessage,
  RepoChatModels,
  RepoChatProject,
  RepoChatStreamEvent,
  SendRepoChatMessagePayload,
} from '../model';

const BASE = '/repo-chats';

export function fetchChatProjects(): Promise<RepoChatProject[]> {
  return fetchProjectsLookup<RepoChatProject>();
}

export function listRepoChats(): Promise<RepoChat[]> {
  return apiRequest<RepoChat[]>(BASE);
}

/** Чаты, в сообщениях которых есть строка {@code query}. */
export function searchRepoChats(query: string): Promise<RepoChat[]> {
  return apiRequest<RepoChat[]>(`${BASE}/search?details=true&q=${encodeURIComponent(query)}`);
}

/** Ветки репозитория проекта; пустой список — remote недоступен, ветку вводят вручную. */
export function fetchRepoChatBranches(projectId: string, repositoryAlias?: string): Promise<RepoChatBranches> {
  const params = new URLSearchParams({ project_id: projectId });
  if (repositoryAlias) params.set('repository_alias', repositoryAlias);
  return apiRequest<RepoChatBranches>(`${BASE}/branches?${params.toString()}`);
}

export function createRepoChat(payload: CreateRepoChatPayload): Promise<RepoChat> {
  return apiRequest<RepoChat>(BASE, { method: 'POST', body: { ...payload } });
}

export function fetchRepoChat(chatId: string, signal?: AbortSignal): Promise<RepoChat> {
  return apiRequest<RepoChat>(`${BASE}/${encodeURIComponent(chatId)}`, { signal });
}

export function deleteRepoChat(chatId: string): Promise<unknown> {
  return apiRequest<unknown>(`${BASE}/${encodeURIComponent(chatId)}`, { method: 'DELETE' });
}

export function fetchRepoChatMessages(chatId: string): Promise<RepoChatMessage[]> {
  return apiRequest<RepoChatMessage[]>(`${BASE}/${encodeURIComponent(chatId)}/messages`);
}

export function fetchRepoChatModels(): Promise<RepoChatModels> {
  return apiRequest<RepoChatModels>(`${BASE}/models`);
}

export function cancelRepoChatTurn(chatId: string): Promise<unknown> {
  return apiRequest<unknown>(`${BASE}/${encodeURIComponent(chatId)}/cancel`, { method: 'POST' });
}

export function fetchRepoChatChanges(chatId: string): Promise<RepoChatChange[]> {
  return apiRequest<RepoChatChange[]>(`${BASE}/${encodeURIComponent(chatId)}/changes`);
}

export function fetchRepoChatDiff(chatId: string, path: string): Promise<{ path: string; diff: string }> {
  return apiRequest<{ path: string; diff: string }>(
    `${BASE}/${encodeURIComponent(chatId)}/diff?path=${encodeURIComponent(path)}`,
  );
}

export function downloadRepoChatPatch(chatId: string): Promise<Blob> {
  return apiRequestBlob(`${BASE}/${encodeURIComponent(chatId)}/patch`);
}

/** NDJSON-стрим хода. Resolves false, если транспорт закрылся без done/error. */
export async function streamRepoChatMessage(
  chatId: string,
  payload: SendRepoChatMessagePayload,
  signal: AbortSignal,
  onEvent: (event: RepoChatStreamEvent) => void,
): Promise<boolean> {
  // Доставляем отправленное задание даже при немедленной смене чата.
  // После принятия сервером навигация отключает только чтение ответа.
  const connection = new AbortController();
  const disconnect = (): void => connection.abort();
  try {
    return await streamAssistantChat({
      url: `${API_PREFIX}${BASE}/${encodeURIComponent(chatId)}/messages/stream`,
      body: payload,
      signal: connection.signal,
      onAccepted: () => {
        if (signal.aborted) disconnect();
        else signal.addEventListener('abort', disconnect, { once: true });
      },
      onEvent: (event: StreamAssistantEvent) => onEvent(event as unknown as RepoChatStreamEvent),
    });
  } finally {
    signal.removeEventListener('abort', disconnect);
  }
}

/** Повторное подключение к идущему ходу: накопленные события, затем живые. */
export function attachRepoChatTurn(
  chatId: string,
  signal: AbortSignal,
  onEvent: (event: RepoChatStreamEvent) => void,
): Promise<boolean> {
  return streamAssistantChat({
    url: `${API_PREFIX}${BASE}/${encodeURIComponent(chatId)}/turn/attach`,
    body: {},
    signal,
    onEvent: (event: StreamAssistantEvent) => onEvent(event as unknown as RepoChatStreamEvent),
  });
}

/** Ответ на вопрос агента; answers === null — пропустить вопрос. */
export function answerRepoChatQuestion(
  chatId: string,
  questionId: string,
  answers: Record<string, string> | null,
): Promise<unknown> {
  return apiRequest<unknown>(
    `${BASE}/${encodeURIComponent(chatId)}/questions/${encodeURIComponent(questionId)}/answer`,
    { method: 'POST', body: answers ? { answers } : { skip: true } },
  );
}
