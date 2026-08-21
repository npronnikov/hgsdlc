import { useEffect, useMemo, useRef, useState } from 'react';
import { useLocation } from 'react-router-dom';
import { fetchCurrentGateId, fetchRunFlowName } from '../api';
import { useRunPolling } from '@shared/lib/useRunPolling';
import { derivePageContext, type DerivedPageContext } from '../model';

export type AssistantMode = 'gate' | 'chat';

export interface AssistantContext {
  /** 'gate' только у автономных gate-страниц (форс без селектора); на run-страницах
   *  режим выбирается строкой селектора (гейт-строка → gate-движок). */
  mode: AssistantMode;
  gateId: string | null;
  runId: string | null;
  /** True пока текущий гейт рана ещё не разрешён — send небезопасен. */
  resolving: boolean;
  /** Run-страница (/run-console, /flow-debug с ?runId=): селектор виден всегда,
   *  к чатам контекста добавляется группа «Гейты рана». */
  gateTab: boolean;
  /** Живой гейт рана (gateTab; поллится). */
  currentGateId: string | null;
  /** benchmark-ран: гейт-строку не авто-выбирать (политика RunConsole). */
  benchmarkRun: boolean;
}

const GATE_ROUTES = ['/human-gate', '/gate-input', '/gate-approval'];
const GATE_TAB_ROUTES = ['/run-console', '/flow-debug'];
const CURRENT_GATE_POLL_MS = 5000;

export type AssistantRouteKind = 'gate-page' | 'gate-tab' | 'chat';

export interface Detected {
  kind: AssistantRouteKind;
  /** gate-page: gateId из query. */
  gateId: string | null;
  runId: string | null;
}

// PURE route detection: автономные gate-страницы форсят gate-режим; run-страницы
// (с ?runId=) не переключают панель целиком — они отдают gateTab, а выбор движка
// остаётся за строкой селектора.
export function detectGateContext(pathname: string, search: string): Detected {
  const params = new URLSearchParams(search);
  const runId = params.get('runId');
  const queryGateId = params.get('gateId');

  if (GATE_ROUTES.includes(pathname)) {
    return { kind: 'gate-page', gateId: queryGateId, runId };
  }
  if (GATE_TAB_ROUTES.includes(pathname) && runId) {
    return { kind: 'gate-tab', gateId: null, runId };
  }
  return { kind: 'chat', gateId: null, runId: null };
}

// PURE: benchmark-раны не авто-выбирают гейт-строку (runConsoleGatePolicy).
export function isBenchmarkFlowName(canonicalName: string | null | undefined): boolean {
  return String(canonicalName || '').startsWith('benchmark:');
}

// Run-страницы: поллим текущий гейт (появление/закрытие переключает авто-выбор
// строки), canonical name рана берём один раз для benchmark-политики.
export function useAssistantMode(): AssistantContext {
  const location = useLocation();
  const { kind, gateId, runId } = detectGateContext(location.pathname, location.search);

  const [currentGateId, setCurrentGateId] = useState<string | null>(null);
  const [resolved, setResolved] = useState(false);
  const [benchmarkRun, setBenchmarkRun] = useState(false);
  const benchmarkKnownRef = useRef(false);

  const gateTab = kind === 'gate-tab' && !!runId;

  // Поллинг: ошибочный тик не подтверждает закрытие гейта (прежнее значение
  // живёт); benchmark-имя добирается тем же тиком, пока не подтвердится.
  useRunPolling(
    async (signal) => {
      if (!runId) return;
      try {
        setCurrentGateId(await fetchCurrentGateId(runId, signal));
      } catch {
        // сбойный тик: currentGateId не трогаем
      }
      setResolved(true);
      if (!benchmarkKnownRef.current) {
        try {
          const name = await fetchRunFlowName(runId, signal);
          if (name !== null) {
            benchmarkKnownRef.current = true;
            setBenchmarkRun(isBenchmarkFlowName(name));
          }
        } catch {
          // ретрай на следующем тике
        }
      }
    },
    [runId],
    { enabled: gateTab, intervalMs: CURRENT_GATE_POLL_MS },
  );

  // Смена рана не должна светить его прежний гейт до первого тика поллинга.
  useEffect(() => {
    setCurrentGateId(null);
    setResolved(false);
    setBenchmarkRun(false);
    benchmarkKnownRef.current = false;
  }, [runId]);

  if (kind === 'gate-page') {
    return {
      mode: gateId ? 'gate' : 'chat',
      gateId,
      runId,
      resolving: false,
      gateTab: false,
      currentGateId: null,
      benchmarkRun: false,
    };
  }
  if (gateTab && runId) {
    return {
      mode: 'chat',
      gateId: null,
      runId,
      resolving: !resolved,
      gateTab: true,
      currentGateId,
      benchmarkRun,
    };
  }
  return { mode: 'chat', gateId: null, runId: null, resolving: false, gateTab: false, currentGateId: null, benchmarkRun: false };
}

// Derives page context from the URL (overlay is a sibling of AppShell, so useParams is empty).
export function useAssistantPageContext(): DerivedPageContext {
  const location = useLocation();
  return useMemo(
    () => derivePageContext(location.pathname, location.search),
    [location.pathname, location.search],
  );
}
