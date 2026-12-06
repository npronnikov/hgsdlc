import { useEffect, useState } from 'react';
import { searchRepoChats } from '../api';
import type { RepoChat } from '../model';

const DEBOUNCE_MS = 300;

/** Чаты с совпадениями в сообщениях, включая старые чаты за пределами боковой панели. */
export function useRepoChatSearch(query: string): { matches: RepoChat[]; searching: boolean } {
  const needle = query.trim();
  const [result, setResult] = useState<{ needle: string; matches: RepoChat[] }>({ needle: '', matches: [] });

  useEffect(() => {
    if (!needle) return undefined;
    let cancelled = false;
    const timer = window.setTimeout(() => {
      searchRepoChats(needle)
        .then((matches) => {
          if (!cancelled) setResult({ needle, matches });
        })
        .catch(() => {
          if (!cancelled) setResult({ needle, matches: [] });
        });
    }, DEBOUNCE_MS);
    return () => {
      cancelled = true;
      window.clearTimeout(timer);
    };
  }, [needle]);

  return {
    matches: needle && result.needle === needle ? result.matches : [],
    searching: needle.length > 0 && result.needle !== needle,
  };
}
