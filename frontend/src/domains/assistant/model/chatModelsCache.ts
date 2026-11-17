import type { ChatModelOption } from '@domains/runtime/gate';

/**
 * chatModelsCache — модульный кэш общего каталога моделей чата (как proposalStore,
 * без React/api-слоя). Один агент рантайма -> одинаковый список у всех сессий, поэтому
 * кэш глобален: прогрев (fetch) делает hooks/chatModelsPrefetch по монтированию
 * оверлея, и селектор модели готов к моменту открытия чата (до выбора беседы
 * и спавна её ACP-сессии).
 */
export interface ChatModelsSnapshot {
  options: ChatModelOption[];
  /** Дефолт платформы (default_coding_model) из каталога; '' = не задан. */
  currentModelId: string;
}

let snapshot: ChatModelsSnapshot | null = null;

export function readChatModels(): ChatModelsSnapshot | null {
  return snapshot;
}

/** Каталог (прогрев): список + дефолт платформы; пустой список игнорируется. */
export function writeCatalogSnapshot(options: ChatModelOption[], currentModelId: string): void {
  if (!options.length) return;
  snapshot = { options, currentModelId };
}

/** Ответ беседы освежает только список (current — дефолт платформы, а не чужой выбор). */
export function writeChatModelOptions(options: ChatModelOption[]): void {
  if (!options.length) return;
  snapshot = { options, currentModelId: snapshot?.currentModelId ?? '' };
}

/** Только для тестов: сброс межтестового модульного состояния. */
export function resetChatModelsCache(): void {
  snapshot = null;
}
