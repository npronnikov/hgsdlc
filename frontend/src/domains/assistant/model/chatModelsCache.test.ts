import { describe, it, expect, vi, beforeEach } from 'vitest';
import type { ChatModelsResponse } from '@domains/runtime/gate';
import { fetchAssistantChatModelCatalog } from '../api';
import {
  prefetchChatModels,
  readChatModels,
  resetChatModelsCache,
  writeChatModelOptions,
} from './chatModelsCache';

// '../api' — importActual-spread (канонический мок-харнесс домена): перегружается
// только каталог-функция, которую consumes сам кэш.
vi.mock('../api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api')>()),
  fetchAssistantChatModelCatalog: vi.fn(),
}));

describe('chatModelsCache', () => {
  beforeEach(() => {
    // resetAllMocks: у persisted-имплементаций нет права протекать между тестами.
    vi.resetAllMocks();
    resetChatModelsCache();
  });

  it('prefetch stores the catalog snapshot with the platform default', async () => {
    vi.mocked(fetchAssistantChatModelCatalog).mockResolvedValue({
      available_models: [{ model_id: 'qwen-max' }, { model_id: 'qwen-plus' }],
      current_model_id: 'qwen-max',
    });

    await prefetchChatModels();

    expect(readChatModels()).toEqual({
      options: [{ model_id: 'qwen-max' }, { model_id: 'qwen-plus' }],
      currentModelId: 'qwen-max',
    });
  });

  it('dedupes concurrent prefetches into a single request', async () => {
    let release!: (value: ChatModelsResponse) => void;
    vi.mocked(fetchAssistantChatModelCatalog).mockImplementation(
      () => new Promise<ChatModelsResponse>((resolve) => {
        release = resolve;
      }),
    );
    const first = prefetchChatModels();
    const second = prefetchChatModels();
    release({ available_models: [{ model_id: 'qwen-max' }], current_model_id: 'qwen-max' });

    await Promise.all([first, second]);

    expect(vi.mocked(fetchAssistantChatModelCatalog)).toHaveBeenCalledTimes(1);
    expect(readChatModels()?.options).toHaveLength(1);
  });

  it('a failed prefetch resolves null and keeps the previous snapshot', async () => {
    writeChatModelOptions([{ model_id: 'qwen-max' }]);
    vi.mocked(fetchAssistantChatModelCatalog).mockRejectedValue(new Error('boom'));

    await expect(prefetchChatModels()).resolves.toBeNull();

    expect(readChatModels()?.options).toEqual([{ model_id: 'qwen-max' }]);
  });

  it('conversation updates refresh options only and ignore empty lists', () => {
    writeChatModelOptions([{ model_id: 'qwen-max' }, { model_id: 'qwen-plus' }]);
    writeChatModelOptions([{ model_id: 'qwen-max' }]);
    writeChatModelOptions([]);

    expect(readChatModels()?.options).toEqual([{ model_id: 'qwen-max' }]);
    // current — дефолт платформы из каталога, ответ беседы его не перезаписывает.
    expect(readChatModels()?.currentModelId).toBe('');
  });
});
