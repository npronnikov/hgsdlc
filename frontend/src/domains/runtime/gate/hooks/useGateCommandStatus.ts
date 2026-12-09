import { useState } from 'react';
import { useRunPolling } from '@shared/index';
import { loadGateCommandStatus } from '../api/gateApi';
import type { GateCommandStatus } from '../model/reviewTypes';

export function useGateCommandStatus(actorScope: string, gateId?: string | null, commandId?: string | null,
  active = true, accepted = false): GateCommandStatus | undefined {
  const key = JSON.stringify([actorScope, gateId, commandId]);
  const [result, setResult] = useState<{ key: string; status: GateCommandStatus | null }>();
  const current = result?.key === key ? result.status : undefined;
  useRunPolling(async (signal) => {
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
      }
    }
  }, [key], { intervalMs: 2000, enabled: active && !!gateId && !!commandId
    && (current === undefined || current === 'accepted') });
  if (current === null) return undefined;
  return current ?? (accepted && commandId ? 'accepted' : undefined);
}
