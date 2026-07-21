/**
 * useRunAuditEvents — хук загрузки audit-событий прогона. Машиная граница: страницы
 * AuditRuntime/AuditAgent/AuditReview зовут этот хук, а не api/fetchRunAuditEvents.
 *
 * Возвращает полный список событий; фильтрация по actor_type/event_type — в UI
 * (как в v1).
 */

import { useEffect, useState } from 'react';
import { message } from '@shared/index';
import { fetchRunAuditEvents } from '../api';
import type { AuditEvent } from '../api';

export interface UseRunAuditEventsArgs {
  runId: string | null | undefined;
}

export interface UseRunAuditEventsResult {
  events: AuditEvent[];
  loading: boolean;
  error: string;
}

export function useRunAuditEvents({ runId }: UseRunAuditEventsArgs): UseRunAuditEventsResult {
  const [events, setEvents] = useState<AuditEvent[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => {
    let cancelled = false;
    const load = async (): Promise<void> => {
      if (!runId) {
        setEvents([]);
        setError('');
        setLoading(false);
        return;
      }
      setLoading(true);
      try {
        const data = await fetchRunAuditEvents(runId);
        if (!cancelled) {
          setEvents(data || []);
          setError('');
        }
      } catch (err) {
        if (!cancelled) {
          // Порт AuditAgent/Review/Runtime.jsx — показывать toast при ошибке загрузки
          // (иначе пустой список неотличим от «нет событий»).
          message.errorFrom(err, 'Failed to load audit events');
          setError((err as Error)?.message || 'Failed to load audit events');
          setEvents([]);
        }
      } finally {
        if (!cancelled) {
          setLoading(false);
        }
      }
    };
    load();
    return () => {
      cancelled = true;
    };
  }, [runId]);

  return { events, loading, error };
}
