import type { RepoChatQuestion, RepoChatStreamEvent } from './types';

export interface ToolCallView {
  id: string;
  title: string;
  kind: string | null;
  status: string | null;
}

export interface PendingQuestion {
  id: string;
  questions: RepoChatQuestion[];
}

/** Состояние идущего хода, собираемое из NDJSON-событий. */
export interface LiveTurn {
  text: string;
  toolCalls: ToolCallView[];
  finished: boolean;
  error: { code: string; message: string } | null;
  /** Вопрос агента, на который ещё нет ответа. */
  question: PendingQuestion | null;
}

export const EMPTY_TURN: LiveTurn = { text: '', toolCalls: [], finished: false, error: null, question: null };

/** Чистый редьюсер: событие стрима → новое состояние хода. ping и неизвестные события не меняют его. */
export function applyStreamEvent(turn: LiveTurn, event: RepoChatStreamEvent): LiveTurn {
  switch (event.type) {
    case 'message':
      return { ...turn, text: turn.text + (event.text ?? '') };
    case 'tool_call': {
      const id = event.id ?? `tool-${turn.toolCalls.length}`;
      const next: ToolCallView = {
        id,
        title: event.title || event.kind || id,
        kind: event.kind ?? null,
        status: event.status ?? null,
      };
      const existing = turn.toolCalls.findIndex((call) => call.id === id);
      const toolCalls = existing >= 0
        ? turn.toolCalls.map((call, index) => (index === existing ? next : call))
        : [...turn.toolCalls, next];
      return { ...turn, toolCalls };
    }
    case 'tool_call_update':
      return {
        ...turn,
        toolCalls: turn.toolCalls.map((call) =>
          call.id === event.id ? { ...call, status: event.status ?? call.status } : call),
      };
    case 'question':
      return event.question_id
        ? { ...turn, question: { id: event.question_id, questions: event.questions ?? [] } }
        : turn;
    case 'question_answered':
      return turn.question?.id === event.question_id ? { ...turn, question: null } : turn;
    case 'done':
      return { ...turn, finished: true, question: null };
    case 'error':
      return {
        ...turn,
        finished: true,
        question: null,
        error: { code: event.code ?? 'error', message: event.message ?? '' },
      };
    default:
      return turn;
  }
}

/** stop_reason ответа attach, когда в чате нет идущего хода. */
export const NO_ACTIVE_TURN = 'no_active_turn';

export function isTerminalEvent(event: RepoChatStreamEvent): boolean {
  return event.type === 'done' || event.type === 'error';
}

/**
 * Ответы карточки вопроса → формат агента: {"0": "…"} по индексам вопросов. Выбранные варианты
 * мультивыбора склеиваются через запятую; свой текст дописывается. Вопрос без ответа пропускается.
 */
export function buildQuestionAnswers(
  questions: RepoChatQuestion[],
  selected: Record<number, string[]>,
  custom: Record<number, string>,
): Record<string, string> {
  const answers: Record<string, string> = {};
  questions.forEach((_question, index) => {
    const parts = [...(selected[index] ?? [])];
    const own = (custom[index] ?? '').trim();
    if (own) parts.push(own);
    if (parts.length > 0) answers[String(index)] = parts.join(', ');
  });
  return answers;
}
