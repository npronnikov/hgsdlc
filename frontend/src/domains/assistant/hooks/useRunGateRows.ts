import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { fetchRunGates, type RunGateSummary } from '../api';
import { accessDenied } from './assistantThreadStore';
import { subscribeGateAskSettled } from './useGateChat';

/** Строка группы «Гейты рана» в селекторе чатов. */
export interface GateRow {
  gateId: string;
  label: string;
  status: string;
  conversationId: string | null;
}

const OPEN_GATE_STATUSES = [
  'awaiting_input',
  'awaiting_assignee_decision',
  'review_in_progress',
  'awaiting_final_assignee_decision',
  'takeover_in_progress',
  'failed_validation',
];

// Вход разрешён только открытым гейтам (статусы в wire — lowercase).
export function isGateOpenForChat(status: string | null | undefined): boolean {
  return OPEN_GATE_STATUSES.includes(String(status || '').toLowerCase());
}

// PURE: гейты с живым разговором + активный гейт (виртуальная строка — разговор
// создастся первым ask'ом); label = chat_title ?? node_id.
export function buildGateRows(gates: RunGateSummary[], currentGateId: string | null): GateRow[] {
  const rows: GateRow[] = [];
  const seen = new Set<string>();
  for (const g of gates) {
    if (g.can_open === false || g.gate_kind === 'ai_clarification') {
      seen.add(g.gate_id);
      continue;
    }
    if (g.chat_conversation_id == null && g.gate_id !== currentGateId) continue;
    rows.push({
      gateId: g.gate_id,
      label: g.chat_title?.trim() || g.node_id,
      status: g.status,
      conversationId: g.chat_conversation_id,
    });
    seen.add(g.gate_id);
  }
  if (currentGateId && !seen.has(currentGateId)) {
    // Живой гейт не попал в список рана (гонка списков / сбойный рефетч):
    // /runs/{id}/gates/current уже подтвердил его — статус оптимистично открыт,
    // иначе один сбой списка запирал чат read-only до смены гейта.
    rows.push({ gateId: currentGateId, label: currentGateId, status: 'awaiting_input', conversationId: null });
  }
  return rows;
}

interface Args {
  /** Run-страница (/run-console, /flow-debug с ?runId=). */
  enabled: boolean;
  visible?: boolean;
  onAccessDenied?: () => void;
  runId: string | null;
  currentGateId: string | null;
}

export interface UseRunGateRows {
  rows: GateRow[];
  /** Выбранная гейт-строка (null = выбран чат). Управляет режимом панели. */
  selectedGateId: string | null;
  selectGate: (gateId: string | null) => void;
}

// Гейт-строки селектора на run-странице: список из /runs/{runId}/gates + авто-выбор
// живого гейта; закрытие гейта возвращает к чату контекста.
export function useRunGateRows({
  enabled, visible = true, runId, currentGateId, onAccessDenied,
}: Args): UseRunGateRows {
  const [gates, setGates] = useState<RunGateSummary[]>([]);
  const [selectedGateId, setSelectedGateId] = useState<string | null>(enabled ? currentGateId : null);
  const [reloadToken, setReloadToken] = useState(0);

  // Список строк: на ран + рефетч при смене живого гейта и после gate-ask
  // (ход создаёт GATE-разговор: label/conversationId строк меняются).
  useEffect(() => {
    if (!visible) return;
    if (!enabled || !runId) {
      setGates([]);
      return;
    }
    let active = true;
    const controller = new AbortController();
    void fetchRunGates(runId, controller.signal)
      .then((list) => {
        if (active) setGates(list);
      })
      .catch(error => {
        // The Run gate list checks the same permission as GET /runs/{id}.
        // A rejection from a single Gate's own chat is handled separately.
        if (active && accessDenied(error)) onAccessDenied?.();
      });
    return () => {
      active = false;
      controller.abort();
    };
  }, [enabled, visible, runId, currentGateId, reloadToken, onAccessDenied]);

  useEffect(() => {
    if (!enabled || !visible) return;
    return subscribeGateAskSettled(owner => {
      if (!owner || owner === runId) setReloadToken(v => v + 1);
    });
  }, [enabled, visible, runId]);

  // Авто-выбор следует только за сменой живого гейта: ручной выбор строки между
  // сменами не перетирается (не боремся с пользователем).
  // Смена рана сбрасывает выбор (строка чужого рана недействительна).
  const previous = useRef({ runId, currentGateId });
  useLayoutEffect(() => {
    if (!visible) return;
    const prev = previous.current;
    const current = enabled ? currentGateId : null;
    previous.current = { runId, currentGateId: current };
    if (!enabled || prev.runId !== runId || (current && current !== prev.currentGateId)) {
      setSelectedGateId(current);
    } else if (!current && prev.currentGateId) {
      // A closed Gate falls back to Run unless the user picked another thread.
      setSelectedGateId(id => id === prev.currentGateId ? null : id);
    }
  }, [enabled, visible, runId, currentGateId]);

  const rows = useMemo(() => buildGateRows(gates, currentGateId), [gates, currentGateId]);
  const selectGate = useCallback((gateId: string | null) => setSelectedGateId(gateId), []);

  return { rows, selectedGateId, selectGate };
}
