import { describe, it, expect, beforeEach } from 'vitest';
import {
  readChatModels,
  resetChatModelsCache,
  writeCatalogSnapshot,
  writeChatModelOptions,
} from './chatModelsCache';

describe('chatModelsCache', () => {
  beforeEach(() => {
    resetChatModelsCache();
  });

  it('catalog seeding writes options with the platform default and ignores empty lists', () => {
    writeCatalogSnapshot([], 'qwen-max');
    expect(readChatModels()).toBeNull();

    writeCatalogSnapshot([{ model_id: 'qwen-max' }, { model_id: 'qwen-plus' }], 'qwen-max');
    expect(readChatModels()).toEqual({
      options: [{ model_id: 'qwen-max' }, { model_id: 'qwen-plus' }],
      currentModelId: 'qwen-max',
    });
  });

  it('conversation updates refresh options only and ignore empty lists', () => {
    writeCatalogSnapshot([{ model_id: 'qwen-max' }, { model_id: 'qwen-plus' }], 'qwen-max');
    writeChatModelOptions([{ model_id: 'qwen-max' }]);
    writeChatModelOptions([]);

    expect(readChatModels()?.options).toEqual([{ model_id: 'qwen-max' }]);
    // current — дефолт платформы из каталога, ответ беседы его не перезаписывает.
    expect(readChatModels()?.currentModelId).toBe('qwen-max');
  });
});
