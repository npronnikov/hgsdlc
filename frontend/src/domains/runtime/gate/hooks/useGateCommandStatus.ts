import { useState } from 'react';
import { useRunSectionRefresh } from '@shared/index';
import { loadGateCommandStatus } from '../api/gateApi';
import type { GateCommandStatus } from '../model/reviewTypes';

export function useGateCommandStatus(actorScope: string, gateId?: string | null, commandId?: string | null,
  active = true, accepted = false, runId?: string | null): GateCommandStatus | undefined {
  const key = JSON.stringify([actorScope, runId, gateId, commandId]);
  const [result, setResult] = useState<{ key: string; status: GateCommandStatus | null }>();
  const current = result?.key === key ? result.status : undefined;
  useRunSectionRefresh(async (signal) => {
    if (!gateId || !commandId) return;
    try {
      const command = await loadGateCommandStatus(gateId, commandId, signal);
      if (!signal.aborted && command.gate_id === gateId && command.command_id === commandId) {
        setResult({ key, status: command.status });
      }
    } catch (error) {
      const status = (error as { status?: number } | null)?.status;
      if (!signal.aborted && (status === 401 || status === 403 || status === 404)) {
        setResult({ key, status: null });
      } else if (!signal.aborted) throw error;
    }
  }, { runId, section: 'gate', resourceKey: key, intervalMs: 5000,
    enabled: (active || current === 'accepted' || (accepted && current === undefined)) && !!gateId && !!commandId,
    repeat: current === undefined || current === 'accepted',
    // A command can be accepted before its first receipt read. Keep tracking it while hidden.
    pauseWhenHidden: false,
    onInvalidate: () => setResult({ key, status: null }) });
  if (current === null) return undefined;
  return current ?? (accepted && commandId ? 'accepted' : undefined);
}
