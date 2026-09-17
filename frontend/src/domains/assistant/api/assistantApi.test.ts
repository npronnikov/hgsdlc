import { derivePageContext } from '../model/pageContext';
import { afterEach, describe, expect, it, vi } from 'vitest';

import {
  buildChatContext,
  createConversation,
  fetchAssistantChatModels,
  fetchCurrentGateId,
  fetchRunGates,
  listConversations,
} from './assistantApi';

// Both sides of the wire pinned in one place: './api' (mount-relative prefix,
// see @shared/api/request.ts) + AssistantController's route
// @GetMapping("/conversations/{id}/chat/models") under @RequestMapping("/api/assistant").
const CHAT_MODELS_URL = './api/assistant/conversations/c1/chat/models';

const jsonResponse = (data: unknown): Response =>
  new Response(JSON.stringify(data), { status: 200, headers: { 'content-type': 'application/json' } });

describe('fetchAssistantChatModels', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
  });

  it('targets the backend chat-models route', async () => {
    const fetchMock = vi.fn(async () => jsonResponse(
      { available_models: [{ model_id: 'qwen-max' }], current_model_id: 'qwen-max' },
    ));
    vi.stubGlobal('fetch', fetchMock);

    const data = await fetchAssistantChatModels('c1');

    expect(fetchMock).toHaveBeenCalledWith(CHAT_MODELS_URL, expect.anything());
    expect(data.current_model_id).toBe('qwen-max');
  });
});

describe('listConversations contextKey filter', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
  });

  it('appends contextKey to the query', async () => {
    const fetchMock = vi.fn(async (_url: RequestInfo | URL, _init?: RequestInit) => jsonResponse([
      { id: 'c1', title: 't', kind: 'ASSISTANT', context_key: 'run:r-1', updated_at: 'now' },
    ]));
    vi.stubGlobal('fetch', fetchMock);

    const page = await listConversations({ contextKey: 'run:r-1' });

    expect(fetchMock).toHaveBeenCalledWith(
      './api/assistant/conversations?contextKey=run%3Ar-1',
      expect.anything(),
    );
    expect(page.items[0]!.context_key).toBe('run:r-1');
    expect(page.items[0]!.kind).toBe('ASSISTANT');
  });

  it('combines contextKey with cursor/limit', async () => {
    const fetchMock = vi.fn(async () => jsonResponse([]));
    vi.stubGlobal('fetch', fetchMock);

    await listConversations({ cursor: 'cur-1', limit: 10, contextKey: 'flow-editor:f-1' });

    expect(fetchMock).toHaveBeenCalledWith(
      './api/assistant/conversations?cursor=cur-1&limit=10&contextKey=flow-editor%3Af-1',
      expect.anything(),
    );
  });

  it('no options -> bare path, no query', async () => {
    const fetchMock = vi.fn(async () => jsonResponse([]));
    vi.stubGlobal('fetch', fetchMock);

    await listConversations();

    expect(fetchMock).toHaveBeenCalledWith('./api/assistant/conversations', expect.anything());
  });

  it('withKind keeps context_key and defaults a missing kind to ASSISTANT', async () => {
    const fetchMock = vi.fn(async (_url: RequestInfo | URL, _init?: RequestInit) => jsonResponse([
      { id: 'c2', title: null, context_key: null, updated_at: 'now' },
    ]));
    vi.stubGlobal('fetch', fetchMock);

    const page = await listConversations({ contextKey: 'x' });

    expect(page.items[0]!.kind).toBe('ASSISTANT');
    expect(page.items[0]!.context_key).toBeNull();
  });
});

describe('createConversation', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
  });

  const createdRow = {
    id: 'c-new',
    title: null,
    kind: 'ASSISTANT',
    context_key: 'run:r-1',
    created_at: 't1',
    updated_at: 't2',
  };

  it('sends {context_key} JSON body when the key is set', async () => {
    const fetchMock = vi.fn(async (_url: RequestInfo | URL, _init?: RequestInit) => jsonResponse(createdRow));
    vi.stubGlobal('fetch', fetchMock);

    const row = await createConversation('run:r-1');

    const [url, init] = fetchMock.mock.calls[0]!;
    expect(url).toBe('./api/assistant/conversations');
    expect(init?.method).toBe('POST');
    expect(JSON.parse(String(init?.body))).toEqual({ context_key: 'run:r-1' });
    expect(row).toEqual(createdRow);
  });

  it('omits the body entirely without a key (legacy POST)', async () => {
    const fetchMock = vi.fn(async (_url: RequestInfo | URL, _init?: RequestInit) => jsonResponse({ ...createdRow, context_key: null }));
    vi.stubGlobal('fetch', fetchMock);

    await createConversation();

    const [, init] = fetchMock.mock.calls[0]!;
    expect(init?.method).toBe('POST');
    // apiRequest's toBody maps "no body" to null — nothing is serialized.
    expect(init?.body).toBeNull();
  });
});

describe('fetchRunGates', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
  });

  it('targets the run gates route and types chat_* fields', async () => {
    const gates = [
      {
        gate_id: 'g-1', run_id: 'r-1', node_id: 'approve-1', gate_kind: 'human_approval',
        status: 'OPENED', chat_conversation_id: 'c-9', chat_title: 'Approve changes',
        opened_at: 't1',
      },
      {
        gate_id: 'g-2', run_id: 'r-1', node_id: 'input-1', gate_kind: 'human_input',
        status: 'CLOSED', chat_conversation_id: null, chat_title: null,
      },
    ];
    const fetchMock = vi.fn(async (_url: RequestInfo | URL, _init?: RequestInit) => jsonResponse(gates));
    vi.stubGlobal('fetch', fetchMock);

    const rows = await fetchRunGates('r-1');

    expect(fetchMock).toHaveBeenCalledWith('./api/runs/r-1/gates', expect.anything());
    expect(rows).toEqual(gates);
    expect(rows[0]!.chat_conversation_id).toBe('c-9');
    expect(rows[1]!.chat_title).toBeNull();
  });

  it('non-array payload degrades to an empty list', async () => {
    const fetchMock = vi.fn(async () => jsonResponse(null));
    vi.stubGlobal('fetch', fetchMock);

    expect(await fetchRunGates('r-1')).toEqual([]);
  });
});

describe('fetchCurrentGateId', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
  });

  it('propagates errors: a failed poll tick must not read as "gate closed"', async () => {
    const fetchMock = vi.fn(async () => new Response('boom', { status: 500 }));
    vi.stubGlobal('fetch', fetchMock);

    await expect(fetchCurrentGateId('r-1')).rejects.toThrow();
  });

  it('returns the gate_id; a confirmed no-gate response resolves to null', async () => {
    const fetchMock = vi.fn(async () => jsonResponse({ gate_id: 'g-9' }));
    vi.stubGlobal('fetch', fetchMock);
    await expect(fetchCurrentGateId('r-1')).resolves.toBe('g-9');
    expect(fetchMock).toHaveBeenCalledWith('./api/runs/r-1/gates/current', expect.anything());

    vi.stubGlobal('fetch', vi.fn(async () => jsonResponse(null)));
    await expect(fetchCurrentGateId('r-1')).resolves.toBeNull();
  });
});


describe('autonomy chat context', () => {
  it('sends selected project and period to the context resolver', () => {
    const payload = buildChatContext('Explain', derivePageContext('/analytics', '?tab=autonomy&project_id=p1&period=7d'));
    expect(payload.ui).toMatchObject({ screen: 'AUTONOMY', tab: '7d' });
    expect(payload.entity_ids).toEqual([{ type: 'PROJECT', id: 'p1' }]);
  });
});
