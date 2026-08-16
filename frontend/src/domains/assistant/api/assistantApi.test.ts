import { afterEach, describe, expect, it, vi } from 'vitest';

import { fetchAssistantChatModels } from './assistantApi';

// Both sides of the wire pinned in one place: must equal AssistantController's
// @GetMapping("/conversations/{id}/chat/models") under @RequestMapping("/api/assistant").
const CHAT_MODELS_URL = '/api/assistant/conversations/c1/chat/models';

describe('fetchAssistantChatModels', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
  });

  it('targets the backend chat-models route', async () => {
    const fetchMock = vi.fn(async () => new Response(
      JSON.stringify({ available_models: [{ model_id: 'qwen-max' }], current_model_id: 'qwen-max' }),
      { status: 200, headers: { 'content-type': 'application/json' } },
    ));
    vi.stubGlobal('fetch', fetchMock);

    const data = await fetchAssistantChatModels('c1');

    expect(fetchMock).toHaveBeenCalledWith(CHAT_MODELS_URL, expect.anything());
    expect(data.current_model_id).toBe('qwen-max');
  });
});
