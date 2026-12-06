import { useCallback, useEffect, useRef, useState } from 'react';
import { deleteRepoChat, listRepoChats } from '../api';
import type { RepoChat } from '../model';

export interface UseRepoChatsResult {
  chats: RepoChat[];
  loading: boolean;
  error: boolean;
  reload: () => void;
  remove: (chatId: string) => Promise<void>;
}

/** Чаты текущего пользователя для боковой панели. */
export function useRepoChats(): UseRepoChatsResult {
  const [chats, setChats] = useState<RepoChat[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState(false);
  const [reloadKey, setReloadKey] = useState(0);
  const sequence = useRef(0);

  const reload = useCallback(() => setReloadKey((value) => value + 1), []);

  useEffect(() => {
    const current = ++sequence.current;
    setLoading(true);
    listRepoChats()
      .then((data) => {
        if (current !== sequence.current) return;
        setChats(Array.isArray(data) ? data : []);
        setError(false);
      })
      .catch(() => {
        if (current === sequence.current) setError(true);
      })
      .finally(() => {
        if (current === sequence.current) setLoading(false);
      });
  }, [reloadKey]);

  const remove = useCallback(async (chatId: string) => {
    await deleteRepoChat(chatId);
    setChats((items) => items.filter((chat) => chat.id !== chatId));
  }, []);

  return { chats, loading, error, reload, remove };
}
