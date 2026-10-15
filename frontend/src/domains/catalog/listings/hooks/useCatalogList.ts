/**
 * useCatalogList — листинг каталога (flows/skills/subagents), параметризованный kind.
 *
 * Порт дословный из frontend/src/pages/{Flows,Skills,Subagents}.jsx:
 *   - URL sync (search/codingAgent/status ↔ useSearchParams), парсинг через normalizeAgent;
 *   - runtime coding_agent (через useRuntimeCodingAgent) применяется как дефолт codingAgent
 *     ОДИН раз, если его ещё нет в URL;
 *   - debounced (250ms) запрос через listCatalog с AbortController;
 *   - load-more через next_cursor (mergePage дедуплит по id);
 *   - codingAgents-список: справочник backend + runtimeAgent + агенты ресурсов.
 *
 * Возвращает всё состояние + сеттеры + reload() для deprecate/remove-draft.
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { useCodingAgents } from '@shared/hooks/useCodingAgents';
import { message } from '@shared/index';
import {
  deprecate as deprecateApi,
  listCatalog,
  removeDraft as removeDraftApi,
} from '../api/catalogApi';
import { useRuntimeCodingAgent } from './useRuntimeCodingAgent';
import {
  appendCatalogScopeParams,
  areFiltersEqual,
  buildQuery,
  emptyFilters,
  mergePage,
  normalizeAgent,
  normalizeCatalogScopes,
} from '../model/listingState';
import type {
  CatalogFilters,
  CatalogItem,
  CatalogResourceKind,
} from '../model/types';

const DEBOUNCE_MS = 250;

// Единственное число kind для user-facing текстов. v1 в тексте ошибки удаления
// draft использовал ед.ч.: "Failed to delete flow/skill/subagent draft"
// (маршрутный kind здесь множественный — flows/skills/subagents).
const KIND_SINGULAR: Record<CatalogResourceKind, string> = {
  flows: 'flow',
  skills: 'skill',
  subagents: 'subagent',
};

function parseFiltersFromSearchParams(params: URLSearchParams): CatalogFilters {
  return {
    search: params.get('search') ?? '',
    codingAgent: normalizeAgent(params.get('codingAgent')),
    scopes: normalizeCatalogScopes(params.getAll('scope')),
  };
}

function buildSearchParams(filters: CatalogFilters): URLSearchParams {
  const params = new URLSearchParams();
  if (filters.search.trim()) params.set('search', filters.search.trim());
  if (filters.codingAgent) params.set('codingAgent', filters.codingAgent);
  appendCatalogScopeParams(params, filters.scopes);
  return params;
}

export interface UseCatalogListResult {
  items: CatalogItem[];
  loading: boolean;
  loadingMore: boolean;
  hasMore: boolean;
  nextCursor: string | null;
  filters: CatalogFilters;
  setFilters: (next: CatalogFilters | ((prev: CatalogFilters) => CatalogFilters)) => void;
  codingAgents: string[];
  reload: () => void;
  loadMore: () => void;
  // Мутации (ui зовёт только эти обёртки; api/ui-граница держится внутри hooks).
  deprecate: (id: string) => Promise<boolean>;
  removeDraft: (ref: { id: string; version: string | null }) => Promise<boolean>;
}

export function useCatalogList(kind: CatalogResourceKind): UseCatalogListResult {
  const { t } = useTranslation();
  const [searchParams, setSearchParams] = useSearchParams();
  const [items, setItems] = useState<CatalogItem[]>([]);
  const [loading, setLoading] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
  const [nextCursor, setNextCursor] = useState<string | null>(null);
  const [hasMore, setHasMore] = useState(false);
  const [filters, setFiltersState] = useState<CatalogFilters>(() => parseFiltersFromSearchParams(searchParams));

  // runtime coding_agent из /settings/runtime (через api-хук; без сетевых вызовов здесь).
  const { agent: runtimeAgent, loaded: runtimeLoaded } = useRuntimeCodingAgent();
  const { agents } = useCodingAgents();

  // Рефы для одноразового применения runtime-агента (как в source).
  const defaultAgentAppliedRef = useRef(false);
  const initialHasCodingAgentFilterRef = useRef<boolean>(searchParams.has('codingAgent'));

  // Sync searchParams → filters (input). Не перезаписываем фильтры, если они эквивалентны.
  useEffect(() => {
    const parsedFilters = parseFiltersFromSearchParams(searchParams);
    setFiltersState((prev) => (areFiltersEqual(prev, parsedFilters) ? prev : parsedFilters));
  }, [searchParams]);

  // Sync filters → searchParams (output).
  useEffect(() => {
    const nextParams = buildSearchParams(filters);
    if (nextParams.toString() !== searchParams.toString()) {
      setSearchParams(nextParams, { replace: true });
    }
  }, [filters, searchParams, setSearchParams]);

  // Применяем runtime-агент ОДИН раз, если в URL не было codingAgent (как в source).
  useEffect(() => {
    if (defaultAgentAppliedRef.current || !runtimeLoaded) {
      return;
    }
    defaultAgentAppliedRef.current = true;
    if (initialHasCodingAgentFilterRef.current || !runtimeAgent) {
      return;
    }
    setFiltersState((prev) => (prev.codingAgent ? prev : { ...prev, codingAgent: runtimeAgent }));
  }, [runtimeAgent, runtimeLoaded]);

  // Список из справочника backend, runtime и загруженных ресурсов.
  const codingAgents = useMemo(() => {
    const merged = new Set<string>(agents.map((agent) => agent.id));
    if (runtimeAgent) merged.add(runtimeAgent);
    items.forEach((item) => {
      const value = normalizeAgent(item.codingAgent);
      if (value) merged.add(value);
    });
    return Array.from(merged).sort();
  }, [agents, items, runtimeAgent]);

  // Загрузка страницы списка. cursor=null → новая первая страница; append=true → добавление.
  const loadPage = useCallback(async (opts: { cursor?: string | null; append?: boolean; signal?: AbortSignal } = {}): Promise<void> => {
    const { cursor = null, append = false, signal } = opts;
    if (append) {
      setLoadingMore(true);
    } else {
      setLoading(true);
    }
    try {
      const query = buildQuery(filters, cursor);
      const data = await listCatalog<CatalogItem>({ kind, query, signal });
      if (append) {
        setItems((prev) => mergePage(prev, data).items);
      } else {
        setItems(data.items);
      }
      setNextCursor(data.next_cursor);
      setHasMore(Boolean(data.has_more));
    } catch (err) {
      const error = err as { name?: string } | undefined;
      if (error?.name === 'AbortError' || signal?.aborted) {
        return;
      }
      message.errorFrom(err, t('catalog.loadFailed', { kind }));
    } finally {
      if (!signal?.aborted) {
        if (append) setLoadingMore(false);
        else setLoading(false);
      }
    }
  }, [filters, kind, t]);

  // Debounced первичная загрузка при изменении фильтров.
  useEffect(() => {
    const controller = new AbortController();
    const handle = setTimeout(() => {
      void loadPage({ cursor: null, append: false, signal: controller.signal });
    }, DEBOUNCE_MS);
    return () => {
      clearTimeout(handle);
      controller.abort();
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [filters.search, filters.codingAgent, filters.scopes, kind]);

  const setFilters = (next: CatalogFilters | ((prev: CatalogFilters) => CatalogFilters)): void => {
    setFiltersState((prev) => (typeof next === 'function' ? (next as (p: CatalogFilters) => CatalogFilters)(prev) : next));
  };

  const reload = useCallback((): void => {
    void loadPage({ cursor: null, append: false });
  }, [loadPage]);

  const loadMore = useCallback((): void => {
    void loadPage({ cursor: nextCursor, append: true });
  }, [loadPage, nextCursor]);

  const deprecate = useCallback(async (id: string): Promise<boolean> => {
    try {
      await deprecateApi(kind, id);
      message.success(t('catalog.deprecationRequested'));
      reload();
      return true;
    } catch (err) {
      message.errorFrom(err, t('catalog.deprecationFailed'));
      return false;
    }
  }, [kind, reload, t]);

  const removeDraft = useCallback(async (ref: { id: string; version: string | null }): Promise<boolean> => {
    try {
      await removeDraftApi(kind, ref);
      message.success(t('catalog.draftDeleted'));
      reload();
      return true;
    } catch (err) {
      message.errorFrom(err, t('catalog.deleteDraftFailed', { kind: KIND_SINGULAR[kind] }));
      return false;
    }
  }, [kind, reload, t]);

  return {
    items,
    loading,
    loadingMore,
    hasMore,
    nextCursor,
    filters,
    setFilters,
    codingAgents,
    reload,
    loadMore,
    deprecate,
    removeDraft,
  };
}

/** Возвращает пустые фильтры (для UI-сброса или тестов). */
export function resetFilters(): CatalogFilters {
  return emptyFilters();
}
