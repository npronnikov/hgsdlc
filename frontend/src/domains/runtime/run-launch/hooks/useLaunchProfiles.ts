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

export interface LaunchProfileSearch {
  searchText: string;
  setSearchText: (value: string) => void;
  results: ProjectLaunchProfile[];
  searching: boolean;
}

/** Ввод → дебаунс → кросс-проектный поиск (имя/проект/флоу). Пустой ввод
 *  очищает результаты мгновенно, без запроса. */
export function useLaunchProfileSearch(): LaunchProfileSearch {
  const [searchText, setSearchText] = useState('');
  const [results, setResults] = useState<ProjectLaunchProfile[]>([]);
  const [searching, setSearching] = useState(false);
  const sequenceRef = useRef(0);
  const timerRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  useEffect(() => {
    if (timerRef.current) {
      clearTimeout(timerRef.current);
    }
    const trimmed = searchText.trim();
    if (!trimmed) {
      sequenceRef.current += 1;
      setResults([]);
      setSearching(false);
      return;
    }
    setSearching(true);
    timerRef.current = setTimeout(() => {
      const sequence = ++sequenceRef.current;
      void search(trimmed)
        .then((items) => {
          if (sequence === sequenceRef.current) {
            setResults(items);
          }
        })
        .catch(() => {
          if (sequence === sequenceRef.current) {
            setResults([]);
          }
        })
        .finally(() => {
          if (sequence === sequenceRef.current) {
            setSearching(false);
          }
        });
    }, SEARCH_DEBOUNCE_MS);
  }, [searchText]);

  useEffect(() => () => {
    if (timerRef.current) {
      clearTimeout(timerRef.current);
    }
  }, []);

  return { searchText, setSearchText, results, searching };
}
