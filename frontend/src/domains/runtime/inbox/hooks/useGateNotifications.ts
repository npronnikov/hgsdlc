import { useEffect, useRef } from 'react';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { getGateDetailPath } from '@shared/lib/runRoutes';
import type { SystemAlert } from '@shared/platform/contract';
import { host } from '@shared/platform/host';
import { useNotificationSettings } from '@shared/platform/notifications';
import { fetchGateRunCreator, fetchGatesInbox } from '../api';

const titles = {
  human_approval: 'runConsole.gateApprovalOpened',
  human_input: 'runConsole.gateInputOpened',
  ai_clarification: 'clarification.opened',
};

interface Gate {
  gate_kind: keyof typeof titles;
  gate_id: string;
  run_id: string;
  node_id?: string;
}

function isGate(value: unknown): value is Gate {
  const gate = value as Partial<Gate> | null;
  return typeof gate?.gate_kind === 'string' && Object.hasOwn(titles, gate.gate_kind)
    && typeof gate.run_id === 'string' && typeof gate.gate_id === 'string';
}

function gateKey(gate: Gate) {
  return gate.run_id + ':' + gate.gate_id;
}

function readSeen(key: string): Set<string> {
  try {
    const ids = JSON.parse(localStorage.getItem(key) ?? '[]');
    return new Set(Array.isArray(ids) ? ids : []);
  } catch {
    return new Set();
  }
}

export function useGateNotifications(userId: string, username?: string) {
  const { t } = useTranslation();
  const { scope, permission } = useNotificationSettings(userId);
  const navigate = useNavigate();
  const navigateRef = useRef(navigate);
  navigateRef.current = navigate;

  useEffect(() => {
    const notifications = host.notifications;
    if (!notifications || !userId || permission !== 'granted') return;
    const setGateBadge = (count: number) => {
      // A missing launcher badge must not block notification delivery.
      void notifications.setBadge(count).catch(() => {});
    };
    const show = notifications.show;
    const key = 'hg.gates:' + scope;
    const alerts = new Map<string, SystemAlert>();
    const ownRuns = new Map<string, boolean>();
    let disposed = false;
    let pending: AbortController | undefined;
    const clearBadge = () => setGateBadge(0);

    async function updateBadge(gates: Gate[], signal: AbortSignal) {
      if (!username) return clearBadge();
      const active = new Set(gates.map(gate => gate.run_id));
      for (const id of ownRuns.keys()) {
        if (!active.has(id)) ownRuns.delete(id);
      }
      // Bound parallel lookups and retain only ownership while the run is in this user's inbox.
      const missing = [...active].filter(id => !ownRuns.has(id));
      for (let i = 0; i < missing.length && !signal.aborted; i += 4) {
        await Promise.all(missing.slice(i, i + 4).map(async id => {
          try {
            const creator = await fetchGateRunCreator(id, signal);
            if (creator) ownRuns.set(id, creator === username);
          } catch {
            // An unverified run stays out of the badge. Retry it on the next poll.
          }
        }));
      }
      if (disposed || signal.aborted) return;
      const mine = gates.filter(gate => ownRuns.get(gate.run_id));
      setGateBadge(new Set(mine.map(gateKey)).size);
    }

    async function publish(gates: Gate[]) {
      if (disposed) return;
      const previous = readSeen(key);
      const current = new Set<string>();
      for (const gate of gates) {
        const id = gateKey(gate);
        if (!previous.has(id) && !current.has(id) && !alerts.has(id)) {
          const title = t(titles[gate.gate_kind]);
          const body = t('desktop.body', { run: gate.run_id.slice(0, 8), node: gate.node_id || t('common.unknown') });
          try {
            const alert = await show(title, body, () => {
              if (disposed || !alerts.has(id)) return;
              navigateRef.current(getGateDetailPath(gate));
              alerts.get(id)?.close();
            });
            if (disposed) {
              alert.close();
              return;
            }
            alerts.set(id, alert);
          } catch {
            // Retry undelivered alerts on the next snapshot, without losing the other gates.
            if (disposed) return;
            continue;
          }
        }
        current.add(id);
      }
      for (const [id, alert] of alerts) {
        if (!current.has(id)) {
          alert.close();
          alerts.delete(id);
        }
      }
      // Keep only open tasks. A task that returns to this user after review is actionable again.
      const encoded = JSON.stringify([...current]);
      if (localStorage.getItem(key) !== encoded) localStorage.setItem(key, encoded);
    }

    async function poll() {
      if (pending || disposed) return;
      const controller = new AbortController();
      pending = controller;
      const timeout = window.setTimeout(() => controller.abort(), 20000);
      try {
        const result = await fetchGatesInbox(controller.signal);
        if (!Array.isArray(result) || controller.signal.aborted || disposed) return;
        const gates = result.filter(isGate);
        await Promise.all([publish(gates), updateBadge(gates, controller.signal)]);
      } catch {
        // Preserve the last successful snapshot across outages. The transport handles 401.
      } finally {
        window.clearTimeout(timeout);
        pending = undefined;
      }
    }

    void poll();
    const timer = window.setInterval(poll, 15000);
    window.addEventListener('focus', poll);
    window.addEventListener('online', poll);
    window.addEventListener('pagehide', clearBadge);
    return () => {
      disposed = true;
      pending?.abort();
      window.clearInterval(timer);
      window.removeEventListener('focus', poll);
      window.removeEventListener('online', poll);
      window.removeEventListener('pagehide', clearBadge);
      clearBadge();
      alerts.forEach(alert => alert.close());
    };
  }, [userId, username, scope, permission, t]);
}
