import type { RepoChat } from './types';

export type ChatBucket = 'today' | 'yesterday' | 'week' | 'earlier';

export interface ChatGroup {
  bucket: ChatBucket;
  chats: RepoChat[];
}

const DAY_MS = 24 * 60 * 60 * 1000;

function startOfDay(date: Date): number {
  return new Date(date.getFullYear(), date.getMonth(), date.getDate()).getTime();
}

export function chatBucket(timestamp: string | null | undefined, now: Date): ChatBucket {
  const time = timestamp ? Date.parse(timestamp) : Number.NaN;
  if (Number.isNaN(time)) return 'earlier';
  const today = startOfDay(now);
  if (time >= today) return 'today';
  if (time >= today - DAY_MS) return 'yesterday';
  if (time >= today - 6 * DAY_MS) return 'week';
  return 'earlier';
}

/** «Сегодня → Вчера → На этой неделе → Раньше» по последней активности; пустые группы опускаются. */
export function groupChatsByDay(chats: readonly RepoChat[], now: Date = new Date()): ChatGroup[] {
  const order: ChatBucket[] = ['today', 'yesterday', 'week', 'earlier'];
  const byBucket = new Map<ChatBucket, RepoChat[]>();
  for (const chat of chats) {
    const bucket = chatBucket(chat.updated_at ?? chat.created_at, now);
    byBucket.set(bucket, [...(byBucket.get(bucket) ?? []), chat]);
  }
  return order
    .filter((bucket) => (byBucket.get(bucket) ?? []).length > 0)
    .map((bucket) => ({ bucket, chats: byBucket.get(bucket) ?? [] }));
}

/** Поиск без учёта регистра по названию, проекту, репозиторию; {@code contentMatchIds} — чаты с совпадением в сообщениях. */
export function filterChats(
  chats: readonly RepoChat[],
  query: string,
  projectNames: Record<string, string>,
  untitled: string,
  contentMatchIds: ReadonlySet<string> = new Set(),
): RepoChat[] {
  const needle = query.trim().toLowerCase();
  if (!needle) return [...chats];
  return chats.filter((chat) => contentMatchIds.has(chat.id) || [
    chat.title || untitled,
    projectNames[chat.project_id] ?? '',
    chat.repository_alias,
  ].some((value) => value.toLowerCase().includes(needle)));
}

/** Время для «Сегодня», дата + время для остальных групп. */
export function chatTimeLabel(timestamp: string | null | undefined, bucket: ChatBucket, locale: string): string {
  const time = timestamp ? Date.parse(timestamp) : Number.NaN;
  if (Number.isNaN(time)) return '';
  const date = new Date(time);
  const clock = date.toLocaleTimeString(locale, { hour: '2-digit', minute: '2-digit' });
  if (bucket === 'today') return clock;
  return `${date.toLocaleDateString(locale, { day: '2-digit', month: '2-digit' })} ${clock}`;
}
