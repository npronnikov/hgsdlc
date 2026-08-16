// Типизированный реестр SSE-событий ассистента. Имена кадров = wire-имена
// бэкенд-enum AssistantEventType; транспорт (shared/api/sse) остаётся нетипизированным
// и отдаёт сырые строки — соответствие обеспечивается здесь. Новое событие =
// новое значение union + обработчик в handlers (Record проверяет полноту на компиляции).

import {
  markAssistantProposalDecided,
  parseAssistantProposal,
  upsertAssistantProposal,
} from './proposalStore';

export type AssistantEventName = 'proposal' | 'proposal_decided';

const handlers: Record<AssistantEventName, (data: unknown) => void> = {
  proposal: (data) => {
    const proposal = parseAssistantProposal(data);
    if (proposal) upsertAssistantProposal(proposal);
  },
  proposal_decided: (data) => {
    const r = data as { id?: unknown; status?: unknown };
    if (typeof r?.id === 'string' && (r.status === 'ACCEPTED' || r.status === 'DECLINED')) {
      markAssistantProposalDecided(r.id, r.status);
    }
  },
};

/** Раздать один SSE-кадр; неизвестные имена молча игнорируются (прямая совместимость). */
export function dispatchAssistantEvent(name: string, data: unknown): void {
  const handler = Object.hasOwn(handlers, name) ? handlers[name as AssistantEventName] : undefined;
  if (handler) handler(data);
}
