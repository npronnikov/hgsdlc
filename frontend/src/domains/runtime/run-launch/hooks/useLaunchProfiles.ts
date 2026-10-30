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
}

/** Открытие загружает список; ввод фильтрует его с задержкой 250 мс. */
export function useLaunchProfileSearch(): LaunchProfileSearch {
  const [open, setOpen] = useState(false);
  const [searchText, setSearchText] = useState('');
  const [results, setResults] = useState<ProjectLaunchProfile[]>([]);
  const [status, setStatus] = useState<LaunchProfileSearchStatus>('idle');
  // Поколение ввода: ответ старого ввода обязан быть отброшен, в том числе
  // когда он приходит в окне дебаунса нового ввода (до отправки нового запроса).
  const sequenceRef = useRef(0);
  const timerRef = useRef<ReturnType<typeof setTimeout> | null>(null);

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
    const trimmed = searchText.trim();
    setStatus('loading');
    const load = (): void => {
      void (trimmed ? search(trimmed) : fetchAccessible())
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
  }, [open, searchText]);

  return {
    open,
    setOpen,
    searchText,
    setSearchText,
    results,
    status,
    searching: status === 'loading',
  };
}
