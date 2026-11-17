import type { ChatModelOption } from '@domains/runtime/gate';
import { fetchAssistantChatModelCatalog } from '../api';

/**
 * chatModelsCache — модульный кэш общего каталога моделей чата (как proposalStore,
 * без React/api-слоя). Один агент рантайма -> одинаковый список у всех сессий, поэтому
 * кэш глобален: оверлей прогревает его при загрузке приложения, и селектор модели
 * готов к моменту открытия чата (до выбора беседы и спавна её ACP-сессии).
 */
export interface ChatModelsSnapshot {
  options: ChatModelOption[];
  /** Дефолт платформы (default_coding_model) из каталога; '' = не задан. */
  currentModelId: string;
}

let snapshot: ChatModelsSnapshot | null = null;
let inFlight: Promise<ChatModelsSnapshot | null> | null = null;

export function readChatModels(): ChatModelsSnapshot | null {
  return snapshot;
}

/** Ответ беседы освежает только список (current — дефолт платформы, а не чужой выбор). */
export function writeChatModelOptions(options: ChatModelOption[]): void {
  if (!options.length) return;
  snapshot = { options, currentModelId: snapshot?.currentModelId ?? '' };
}

/** Однократный (дедуплицированный) запрос каталога; ошибка не фатальна — null. */
export function prefetchChatModels(): Promise<ChatModelsSnapshot | null> {
  if (!inFlight) {
    inFlight = fetchAssistantChatModelCatalog()
      .then((data) => {
        const options = data.available_models ?? [];
        if (options.length) {
          snapshot = { options, currentModelId: data.current_model_id || '' };
        }
        return snapshot;
      })
      .catch(() => null)
      .finally(() => {
        inFlight = null;
      });
  }
  return inFlight;
}

/** Только для тестов: сброс межтестового модульного состояния. */
export function resetChatModelsCache(): void {
  snapshot = null;
  inFlight = null;
}
