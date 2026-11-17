import { fetchAssistantChatModelCatalog } from '../api';
import { readChatModels, writeCatalogSnapshot, type ChatModelsSnapshot } from '../model/chatModelsCache';

// Сетевая половина кэша каталога: model/chatModelsCache — чистый стор, fetch
// живёт здесь (hooks-слой), как требует послойность 05-decision.md §5.6.
let inFlight: Promise<ChatModelsSnapshot | null> | null = null;

/** Однократный (дедуплицированный) запрос каталога; ошибка не фатальна — null. */
export function prefetchChatModels(): Promise<ChatModelsSnapshot | null> {
  if (!inFlight) {
    inFlight = fetchAssistantChatModelCatalog()
      .then((data) => {
        writeCatalogSnapshot(data.available_models ?? [], data.current_model_id || '');
        return readChatModels();
      })
      .catch(() => null)
      .finally(() => {
        inFlight = null;
      });
  }
  return inFlight;
}
