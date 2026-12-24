/**
 * useLaunchProfiles — сетевой шлюз конфигураций запуска для UI-слоя
 * (05-decision §5.6: ui не импортирует api напрямую — только через hooks).
 *
 * useLaunchProfileSearch() инкапсулирует ввод с дебаунсом и кросс-проектный
 * поиск; fetchProjectLaunchProfiles/saveProjectLaunchProfile — переэкспорт
 * сетевых функций для императивных потоков страницы (сейв по кнопке,
 * CAS-чтение версий перед сохранением).
 */

import { useEffect, useRef, useState } from 'react';

import {
  fetchAccessibleLaunchProfiles as fetchAccessible,
  fetchProjectLaunchProfiles as fetchProfiles,
  saveProjectLaunchProfile as saveProfile,
  searchLaunchProfiles as search,
} from '../api/launchProfilesApi';
import type { ProjectLaunchProfile, SaveLaunchProfilePayload } from '../model/launchProfileTypes';

const SEARCH_DEBOUNCE_MS = 250;

export function fetchProjectLaunchProfiles(projectId: string): Promise<ProjectLaunchProfile[]> {
  return fetchProfiles(projectId);
}

export function saveProjectLaunchProfile(
  projectId: string,
  payload: SaveLaunchProfilePayload,
): Promise<ProjectLaunchProfile> {
  return saveProfile(projectId, payload);
}

/**
 * `error` отделён от `success` с пустым списком: сбой запроса и отсутствие
 * совпадений — разные сообщения в консоли запуска, их нельзя различить по
 * длине результатов.
 */
export type LaunchProfileSearchStatus = 'idle' | 'loading' | 'success' | 'error';

export interface LaunchProfileSearch {
  open: boolean;
  setOpen: (value: boolean) => void;
  searchText: string;
  setSearchText: (value: string) => void;
  results: ProjectLaunchProfile[];
  status: LaunchProfileSearchStatus;
  searching: boolean;
  emptyProject: boolean;
}

/** Открытие загружает список; ввод фильтрует его с задержкой 250 мс. */
export function useLaunchProfileSearch(projectId?: string | null): LaunchProfileSearch {
  // undefined = cross-project search, null = no project selected yet.
  const [scope, setScope] = useState<string | null | undefined>(null);
  const open = scope !== null && scope === projectId;
  const setOpen = (value: boolean) => {
    setScope(value ? projectId : null);
    if (!value) setSearchText('');
  };
  const [searchText, setSearchText] = useState('');
  const [results, setResults] = useState<ProjectLaunchProfile[]>([]);
  const [status, setStatus] = useState<LaunchProfileSearchStatus>('idle');
  // Поколение ввода: ответ старого ввода обязан быть отброшен, в том числе
  // когда он приходит в окне дебаунса нового ввода (до отправки нового запроса).
  const sequenceRef = useRef(0);
  const timerRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  const [retry, setRetry] = useState(0);
  const query = projectId ? '' : searchText.trim();
  useEffect(() => {
    setScope(null);
    setSearchText('');
  }, [projectId]);

  useEffect(() => {
    if (timerRef.current) {
      clearTimeout(timerRef.current);
      timerRef.current = null;
    }
    // поколение привязывается к вводу, а не к отправке запроса
    const sequence = ++sequenceRef.current;
    setResults([]);
    if (!open) {
      setStatus('idle');
      return;
    }
    const trimmed = query;
    setStatus('loading');
    const load = (): void => {
      void (projectId ? fetchProfiles(projectId) : trimmed ? search(trimmed) : fetchAccessible())
        .then((items) => {
          if (sequence !== sequenceRef.current) {
            return;
          }
          setResults(items);
          setStatus('success');
        })
        .catch(() => {
          if (sequence !== sequenceRef.current) {
            return;
          }
          setResults([]);
          setStatus('error');
        });
    };
    if (trimmed) {
      timerRef.current = setTimeout(load, SEARCH_DEBOUNCE_MS);
    } else {
      load();
    }
    return () => {
      if (timerRef.current) {
        clearTimeout(timerRef.current);
      }
      sequenceRef.current += 1;
    };
  }, [open, query, projectId, retry]);

  const filter = searchText.trim().toLowerCase();
  const matches = projectId && filter ? results.filter(item =>
    [item.name, item.project_name, item.flow_canonical_name].some(value => value?.toLowerCase().includes(filter)),
  ) : results;

  return {
    open,
    setOpen,
    searchText,
    setSearchText(value) {
      setSearchText(value);
      if (projectId && status === 'error' && value !== searchText) setRetry(attempt => attempt + 1);
    },
    results: matches,
    status,
    emptyProject: Boolean(projectId && status === 'success' && !results.length),
    searching: status === 'loading',
  };
}
