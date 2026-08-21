import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { fetchRunGates, type RunGateSummary } from '../api';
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
  'awaiting_decision',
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
  runId: string | null;
  currentGateId: string | null;
  benchmarkRun: boolean;
}

export interface UseRunGateRows {
  rows: GateRow[];
  /** Выбранная гейт-строка (null = выбран чат). Управляет режимом панели. */
  selectedGateId: string | null;
  selectGate: (gateId: string | null) => void;
}

// Гейт-строки селектора на run-странице: список из /runs/{runId}/gates + авто-выбор
// живого гейта (кроме benchmark-ранов); закрытие гейта возвращает к чату контекста.
export function useRunGateRows({ enabled, runId, currentGateId, benchmarkRun }: Args): UseRunGateRows {
  const [gates, setGates] = useState<RunGateSummary[]>([]);
  const [selectedGateId, setSelectedGateId] = useState<string | null>(null);
  const [reloadToken, setReloadToken] = useState(0);

  // Список строк: на ран + рефетч при смене живого гейта и после gate-ask
  // (ход создаёт GATE-разговор: label/conversationId строк меняются).
  useEffect(() => {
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
      .catch(() => {
        // Сбойный рефетч не гасит прежний список.
      });
    return () => {
      active = false;
      controller.abort();
    };
  }, [enabled, runId, currentGateId, reloadToken]);

  useEffect(() => {
    if (!enabled) return;
    return subscribeGateAskSettled(() => setReloadToken((v) => v + 1));
  }, [enabled]);

  // Авто-выбор следует только за сменой живого гейта: ручной выбор строки между
  // сменами не перетирается (не боремся с пользователем).
  // Смена рана сбрасывает выбор (строка чужого рана недействительна).
  useEffect(() => {
    setSelectedGateId(null);
  }, [runId]);

  const prevCurrentRef = useRef<string | null>(null);
  useEffect(() => {
    const prev = prevCurrentRef.current;
    prevCurrentRef.current = currentGateId;
    if (!enabled) {
      setSelectedGateId(null);
      return;
    }
    if (currentGateId && !benchmarkRun) {
      setSelectedGateId(currentGateId);
      return;
    }
    // benchmark-ран (политика RunConsole): живой гейт не авто-выбирается,
    // преждевременный авто-выбор откатывается; ручной выбор другой строки жив.
    if (currentGateId && benchmarkRun) {
      setSelectedGateId((cur) => (cur === currentGateId ? null : cur));
      return;
    }
    // Гейт закрылся/исчез — авто-возврат к чату контекста run:{runId}; вручную
    // выбранная другая строка остаётся с пользователем.
    if (!currentGateId && prev) setSelectedGateId((cur) => (cur === prev ? null : cur));
  }, [enabled, currentGateId, benchmarkRun]);

  const rows = useMemo(() => buildGateRows(gates, currentGateId), [gates, currentGateId]);
  const selectGate = useCallback((gateId: string | null) => setSelectedGateId(gateId), []);

  return { rows, selectedGateId, selectGate };
}
