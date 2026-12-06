import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ApiRequestError, message as notify } from '@shared/index';
import {
  answerRepoChatQuestion,
  attachRepoChatTurn,
  cancelRepoChatTurn,
  fetchRepoChat,
  fetchRepoChatMessages,
  streamRepoChatMessage,
} from '../api';
import {
  applyStreamEvent,
  EMPTY_TURN,
  isTerminalEvent,
  NO_ACTIVE_TURN,
  type LiveTurn,
  type RepoChat,
  type RepoChatMessage,
  type RepoChatMode,
  type RepoChatStreamEvent,
} from '../model';

const PREPARE_POLL_MS = 1000;
/** Пауза перед повтором опроса после временной ошибки (сеть, 5xx). */
const POLL_RETRY_MS = 3000;

/** Чата нет или он недоступен пользователю; всё остальное — временный сбой, опрос повторяется. */
function isChatGone(error: unknown): boolean {
  return error instanceof ApiRequestError && (error.status === 404 || error.status === 403);
}
/** Сколько раз подряд переподключаться к ходу, если стрим оборвался без терминального события. */
const MAX_REATTACH = 20;
/** Шаг и потолок паузы между переподключениями; первое переподключение — сразу. */
const REATTACH_STEP_MS = 500;
const REATTACH_MAX_DELAY_MS = 5000;

/** Пауза перед переподключением номер {@code attempt} (1 — первое). */
export function reattachDelayMs(attempt: number): number {
  return Math.min(REATTACH_STEP_MS * Math.max(0, attempt - 1), REATTACH_MAX_DELAY_MS);
}

/** Ожидание, прерываемое signal: уход со страницы не ждёт конца паузы. */
function pause(ms: number, signal: AbortSignal): Promise<void> {
  if (ms <= 0 || signal.aborted) return Promise.resolve();
  return new Promise((resolve) => {
    const done = (): void => {
      window.clearTimeout(timer);
      signal.removeEventListener('abort', done);
      resolve();
    };
    const timer = window.setTimeout(done, ms);
    signal.addEventListener('abort', done);
  });
}

export interface UseRepoChatConversationResult {
  chat: RepoChat | null;
  notFound: boolean;
  messages: RepoChatMessage[];
  pendingUserMessage: string | null;
  liveTurn: LiveTurn | null;
  streaming: boolean;
  /** Resolves false, если ход не удалось запустить: сообщение не отправлено. */
  send: (text: string, mode: RepoChatMode, model?: string) => Promise<boolean>;
  stop: () => void;
  /** Ответить на вопрос агента; null — пропустить. */
  answerQuestion: (questionId: string, answers: Record<string, string> | null) => Promise<boolean>;
  /** Растёт после каждого завершённого хода — сигнал перечитать изменения. */
  turnRevision: number;
}

type StreamStarter = (signal: AbortSignal, onEvent: (event: RepoChatStreamEvent) => void) => Promise<boolean>;

/**
 * Чат: опрос подготовки песочницы, история, ход со стримингом и остановка. Ход агента живёт на
 * сервере независимо от страницы: уход только отключает стрим, а при возвращении (или обрыве
 * соединения) хук подключается к идущему ходу заново и получает накопленный ответ.
 */
export function useRepoChatConversation(chatId: string | undefined): UseRepoChatConversationResult {
  const { t } = useTranslation();
  const [chat, setChat] = useState<RepoChat | null>(null);
  const [notFound, setNotFound] = useState(false);
  const [messages, setMessages] = useState<RepoChatMessage[]>([]);
  const [pendingUserMessage, setPendingUserMessage] = useState<string | null>(null);
  const [liveTurn, setLiveTurn] = useState<LiveTurn | null>(null);
  const [streaming, setStreaming] = useState(false);
  const [turnRevision, setTurnRevision] = useState(0);
  const lifecycle = useRef<AbortController | null>(null);
  const following = useRef(false);

  const reloadMessages = useCallback(async (id: string, signal: AbortSignal) => {
    const [data, fresh] = await Promise.all([fetchRepoChatMessages(id), fetchRepoChat(id, signal)]);
    if (signal.aborted) return;
    setMessages(data);
    setChat(fresh);
  }, []);

  /**
   * Следит за ходом до терминального события: первый стрим запускает `start`, при обрыве
   * без терминала — переподключение через attach. Отмена signal (уход со страницы) только
   * отключает клиента — ход на сервере продолжается. Обрыв сети (в том числе ошибка fetch/чтения)
   * тоже ведёт к переподключению. Resolves false, если сервер отклонил первый запрос (ход не
   * начался) или после обрыва первого запроса сервер не знает об идущем ходе.
   */
  const follow = useCallback(async (id: string, start: StreamStarter | null, signal: AbortSignal): Promise<boolean> => {
    following.current = true;
    setStreaming(true);
    setLiveTurn(EMPTY_TURN);
    let terminal = false;
    let started = true;
    let events = 0;
    let noActiveTurn = false;
    let replay = EMPTY_TURN;
    const onEvent = (event: RepoChatStreamEvent): void => {
      if (signal.aborted) return;
      if (isTerminalEvent(event)) terminal = true;
      if (event.type === 'done' && event.stop_reason === NO_ACTIVE_TURN) {
        noActiveTurn = true;
        setLiveTurn(null);
        return;
      }
      events += 1;
      if (event.type === 'ping') return;
      replay = applyStreamEvent(replay, event);
      setLiveTurn(replay);
    };
    try {
      const attach: StreamStarter = (s, handler) => attachRepoChatTurn(id, s, handler);
      let next = start ?? attach;
      // первый запрос оборвался до единого события: начался ли ход, решит ответ attach
      let firstFailedSilently = false;
      let lastError: unknown = null;
      for (let attempt = 0; !terminal && !signal.aborted && attempt <= MAX_REATTACH; attempt += 1) {
        if (attempt > 0) {
          // сеть «мигает»: не долбим сервер переподключениями подряд
          await pause(reattachDelayMs(attempt), signal);
          if (signal.aborted) break;
          replay = EMPTY_TURN; // attach повторяет ход с начала
        }
        try {
          await next(signal, onEvent);
          lastError = null;
        } catch (error) {
          if (signal.aborted) break;
          // ответ сервера с HTTP-статусом: на первый запрос — ход не начался (занят, не готов),
          // на attach — чат недоступен; ждать дальше нечего
          if (error instanceof ApiRequestError && (next === start || error.status < 500)) {
            if (attempt === 0) started = false;
            throw error;
          }
          // обрыв сети: ход на сервере продолжается независимо от соединения — переподключаемся
          if (attempt === 0 && events === 0) firstFailedSilently = true;
          lastError = error;
        }
        next = attach;
      }
      if (firstFailedSilently && noActiveTurn && events === 0) {
        // сервер не видел хода (или он ничего не прислал): текст сообщения возвращается в поле ввода
        started = false;
      }
      if (!terminal && lastError && !signal.aborted) throw lastError;
    } catch (error) {
      if (!signal.aborted) notify.errorFrom(error, t('repoChat.errors.send'));
    } finally {
      if (!signal.aborted) {
        try {
          await reloadMessages(id, signal);
        } catch {
          // история перечитается при следующем открытии чата
        }
      }
      if (!signal.aborted) {
        following.current = false;
        setStreaming(false);
        setPendingUserMessage(null);
        setLiveTurn(null);
        setTurnRevision((value) => value + 1);
      }
    }
    return started;
  }, [reloadMessages, t]);

  useEffect(() => {
    following.current = false;
    setChat(null);
    setMessages([]);
    setNotFound(false);
    setLiveTurn(null);
    setPendingUserMessage(null);
    setStreaming(false);
    if (!chatId) return undefined;
    const controller = new AbortController();
    lifecycle.current = controller;
    let timer: number | undefined;
    let loadedDuringPreparation = false;
    const poll = (): void => {
      fetchRepoChat(chatId, controller.signal)
        .then((data) => {
          if (controller.signal.aborted) return;
          setChat(data);
          if (data.status === 'preparing') {
            if (!loadedDuringPreparation) void loadHistory();
            loadedDuringPreparation = true;
            timer = window.setTimeout(poll, PREPARE_POLL_MS);
          } else {
            void loadHistory();
            if (!data.turn_active || following.current) return;
            // ход начат раньше (на другой вкладке или до ухода со страницы) — подключаемся
            void follow(chatId, null, controller.signal);
          }
        })
        .catch((error: unknown) => {
          if (controller.signal.aborted) return;
          if (isChatGone(error)) setNotFound(true);
          else timer = window.setTimeout(poll, POLL_RETRY_MS);
        });
    };
    const loadHistory = async (): Promise<void> => {
      while (!controller.signal.aborted) {
        try {
          const data = await fetchRepoChatMessages(chatId);
          if (!controller.signal.aborted) setMessages((current) => data.length >= current.length ? data : current);
          return;
        } catch (error) {
          if (isChatGone(error)) return;
          await pause(POLL_RETRY_MS, controller.signal);
        }
      }
    };
    poll();
    return () => {
      controller.abort();
      if (timer) window.clearTimeout(timer);
      lifecycle.current = null;
    };
  }, [chatId, follow]);

  const send = useCallback(async (text: string, mode: RepoChatMode, model?: string) => {
    const trimmed = text.trim();
    const signal = lifecycle.current?.signal;
    if (!chatId || !trimmed || following.current || streaming || !signal) return false;
    setPendingUserMessage(trimmed);
    return follow(chatId, (s, onEvent) => streamRepoChatMessage(chatId, { message: trimmed, mode, model }, s, onEvent), signal);
  }, [chatId, follow, streaming]);

  const stop = useCallback(() => {
    if (!chatId) return;
    cancelRepoChatTurn(chatId).catch((error: unknown) => notify.errorFrom(error, t('repoChat.errors.stop')));
  }, [chatId, t]);

  const answerQuestion = useCallback(async (questionId: string, answers: Record<string, string> | null) => {
    if (!chatId) return false;
    try {
      await answerRepoChatQuestion(chatId, questionId, answers);
      return true;
    } catch (error) {
      notify.errorFrom(error, t('repoChat.errors.answer'));
      return false;
    }
  }, [chatId, t]);

  return {
    chat, notFound, messages, pendingUserMessage, liveTurn, streaming, send, stop, answerQuestion, turnRevision,
  };
}
