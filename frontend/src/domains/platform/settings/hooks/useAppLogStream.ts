/**
 * useAppLogStream — живой хвост лога приложения для Settings → «Журнал сервера».
 *
 * Тот же транспорт, что у ассистента (streamAssistantEvents: fetch + Bearer,
 * EventSource не умеет заголовки), а while-цикл с переподключением — паттерн
 * domains/assistant/hooks/useAssistantProposalEvents.ts: сервер держит канал
 * вечно (heartbeat), чистый resolve = обрыв сокета → ресабскрайб.
 * Preflight-запроса нет: выключенное файловое логирование сообщает сам стрим
 * единственным кадром `disabled`.
 *
 * Кадры (JSON, snake_case): `snapshot`/`reset` заменяют буфер целиком (reset —
 * ролловер файла, snapshot ресинкает состояние после реконнекта), `log` —
 * дельта, аппендится. Буфер ограничен сверху: при превышении капа голова
 * срезается до первого \n (целые строки; заодно не рвём UTF-8 границы).
 */

import { useCallback, useEffect, useRef, useState } from 'react';
import { streamAssistantEvents, type AssistantSseEvent } from '@shared/index';

/** Путь SSE-стрима хвоста лога (без API_PREFIX — его добавляет транспорт). */
const APP_LOG_STREAM_PATH = '/app-logs/stream';

// Сервер не закрывает SSE-канал намеренно (heartbeat держит его живым), поэтому
// чистый resolve значит обрыв сокета — переподписываемся с короткой задержкой.
const RECONNECT_DELAY_MS = 5000;

// Клиентский кап буфера: серверный tail-кадр ≤ tailBytes (256К), но за долгую
// сессию лог растёт — держим окно в полмегабайта, старшее уходит из UI.
// Считаем в код-юнитах строки (консервативная оценка байтов), выравнивание по \n.
const MAX_LOG_BUFFER_BYTES = 512 * 1024;

export type AppLogStreamStatus = 'connecting' | 'live' | 'reconnecting' | 'disabled' | 'offline';

export interface UseAppLogStreamResult {
  content: string;
  status: AppLogStreamStatus;
  /** Сколько байт срезано с головы буфера клиентским капом (хвост, не весь лог). */
  trimmedBytes: number;
}

interface AppLogFrame {
  content?: unknown;
}

/** Срез головы до первого \n от точки переполнения; без \n — буфер сбрасывается целиком. */
function capBuffer(value: string): { content: string; trimmed: number } {
  if (value.length <= MAX_LOG_BUFFER_BYTES) {
    return { content: value, trimmed: 0 };
  }
  const overflowAt = value.length - MAX_LOG_BUFFER_BYTES;
  const newlineIndex = value.indexOf('\n', overflowAt);
  const head = newlineIndex === -1 ? value.length : newlineIndex + 1;
  return { content: value.slice(head), trimmed: head };
}

// 401 уже разлогинил пользователя (UNAUTHORIZED_EVENT из транспорта — AuthProvider
// редиректит); ретраить бессмысленно. 403 — без права на журнал: не «ошибка сети»,
// ретраить тоже незачем. Контракт сообщения — префикс '401'/'403' (см.
// unauthorizedError в shared/api/request.ts), envelope-ошибка несёт status.
function isStatus(e: unknown, status: number): boolean {
  if ((e as { status?: number } | null)?.status === status) {
    return true;
  }
  return ((e as Error | null)?.message ?? '').startsWith(String(status));
}

export function useAppLogStream(
  workerId?: string,
  enabled = true,
  incarnationId?: string,
): UseAppLogStreamResult {
  const [content, setContent] = useState('');
  const [status, setStatus] = useState<AppLogStreamStatus>('connecting');
  const [trimmedBytes, setTrimmedBytes] = useState(0);
  // Зеркало буфера для синхронных чтений в колбэках SSE: content+trimmedBytes
  // обновляются всегда парой, ref не даёт им разъехаться между кадрами.
  const bufferRef = useRef('');
  const trimmedRef = useRef(0);

  const replaceBuffer = useCallback((value: string): void => {
    const capped = capBuffer(value);
    bufferRef.current = capped.content;
    trimmedRef.current = capped.trimmed;
    setContent(capped.content);
    setTrimmedBytes(capped.trimmed);
  }, []);

  const appendBuffer = useCallback((delta: string): void => {
    const capped = capBuffer(bufferRef.current + delta);
    bufferRef.current = capped.content;
    trimmedRef.current += capped.trimmed;
    setContent(capped.content);
    setTrimmedBytes(trimmedRef.current);
  }, []);

  useEffect(() => {
    replaceBuffer('');
    setStatus('connecting');
    if (!enabled) return;
    const controller = new AbortController();
    let stopped = false;
    let disabledSeen = false;
    let offlineSeen = false;
    const path = workerId == null ? APP_LOG_STREAM_PATH
      : `${APP_LOG_STREAM_PATH}?${new URLSearchParams({ worker_id: workerId })}`;

    const handleFrame = ({ event, data }: AssistantSseEvent): void => {
      if (stopped || controller.signal.aborted) return;
      if (event === 'offline') {
        offlineSeen = true;
        replaceBuffer('');
        setStatus('offline');
        return;
      }
      if (event === 'disabled') {
        // файловое логирование выключено: стрим завершится сам, реконнект не нужен
        disabledSeen = true;
        setStatus('disabled');
        controller.abort();
        return;
      }
      let parsed: AppLogFrame;
      try {
        parsed = JSON.parse(data) as AppLogFrame;
      } catch {
        return;
      }
      if (typeof parsed.content !== 'string') {
        return;
      }
      if (event === 'snapshot' || event === 'reset') {
        setStatus('live');
        replaceBuffer(parsed.content);
      } else if (event === 'log') {
        appendBuffer(parsed.content);
      }
    };

    const run = async (): Promise<void> => {
      while (!stopped && !disabledSeen) {
        try {
          offlineSeen = false;
          if (workerId == null) setStatus('live');
          await streamAssistantEvents({
            path,
            signal: controller.signal,
            onEvent: handleFrame,
          });
        } catch (e) {
          if (stopped || controller.signal.aborted) return;
          if (isStatus(e, 401)) return;
          if (isStatus(e, 503)) {
            offlineSeen = true;
            replaceBuffer('');
            setStatus('offline');
          }
          // без права на журнал ретраить незачем: показываем disabled и замолкаем
          if (isStatus(e, 403)) {
            setStatus('disabled');
            return;
          }
        }
        if (stopped || disabledSeen) return;
        if (!offlineSeen) setStatus('reconnecting');
        await new Promise((resolve) => setTimeout(resolve, RECONNECT_DELAY_MS));
      }
    };
    void run();

    return () => {
      stopped = true;
      controller.abort();
    };
  }, [appendBuffer, enabled, incarnationId, replaceBuffer, workerId]);

  return { content, status, trimmedBytes };
}
