// Слитный сьют: 6 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { afterEach, describe, expect, it, vi, beforeEach } from 'vitest';
import { buildChatContext, createConversation, fetchAssistantChatModels, fetchCurrentGateId, fetchRunGates, listConversations } from './api/assistantApi';
import { setFlowEditorLiveState, resetFlowEditorLiveState, buildFlowEditorChanges } from './model/flowEditorLiveState';
import { prependOlderMessages, type ChatMessage, type ConversationSummary } from './model/messages';
import { AssistantScreen, deriveAssistantScreen, deriveContextKey, derivePageContext, ROUTE_SCREEN_MAP } from './model/pageContext';
import { parseAssistantProposal, flowEditPayloadOf, getAssistantProposals, subscribeAssistantProposals, upsertAssistantProposal, markAssistantProposalDecided, dismissAssistantProposal, resetAssistantProposals, FLOW_EDIT_TYPE } from './model/proposalStore';
import { routeMeta } from '@app/shell';

describe('assistantApi.test', () => {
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

  it('excludes AI clarifications from current gate chat', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => jsonResponse({ gate_id: 'g-9', gate_kind: 'ai_clarification' })));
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
});

describe('flowEditorLiveState.test', () => {
describe('buildFlowEditorChanges (pure store reader)', () => {
  beforeEach(() => {
    resetFlowEditorLiveState();
  });

  it('empty store -> []', () => {
    expect(buildFlowEditorChanges()).toEqual([]);
  });

  it('published snapshot -> single change with live fields', () => {
    setFlowEditorLiveState({
      flowId: 'f-1',
      currentYaml: 'id: f-1\nnodes:\n  - id: n1\n',
      selectedNodeId: 'n1',
      validationErrors: ['missing field'],
    });
    expect(buildFlowEditorChanges()).toEqual([
      {
        currentYaml: 'id: f-1\nnodes:\n  - id: n1\n',
        selectedNodeId: 'n1',
        validationErrors: ['missing field'],
      },
    ]);
  });

  it('reset clears the snapshot -> []', () => {
    setFlowEditorLiveState({
      flowId: 'f-1',
      currentYaml: 'x',
      selectedNodeId: null,
      validationErrors: [],
    });
    expect(buildFlowEditorChanges().length).toBe(1);
    resetFlowEditorLiveState();
    expect(buildFlowEditorChanges()).toEqual([]);
  });

  it('null publish clears the snapshot -> []', () => {
    setFlowEditorLiveState({
      flowId: 'f-1',
      currentYaml: 'x',
      selectedNodeId: null,
      validationErrors: [],
    });
    setFlowEditorLiveState(null);
    expect(buildFlowEditorChanges()).toEqual([]);
  });

  it('head-caps an oversized live yaml', () => {
    const huge = 'x'.repeat(20_000);
    setFlowEditorLiveState({
      flowId: 'f-1',
      currentYaml: huge,
      selectedNodeId: null,
      validationErrors: [],
    });
    const changes = buildFlowEditorChanges();
    expect(changes.length).toBe(1);
    const yaml = changes[0]!.currentYaml!;
    // Cap is 16_000 + truncation marker suffix.
    expect(yaml.length).toBeLessThan(huge.length);
    expect(yaml.startsWith('x'.repeat(16_000))).toBe(true);
    expect(yaml.endsWith('…[truncated]')).toBe(true);
  });

  it('publishes an unsaved brand-new flow (no flowId but has yaml)', () => {
    setFlowEditorLiveState({
      flowId: null,
      currentYaml: 'id: new-flow\n',
      selectedNodeId: null,
      validationErrors: [],
    });
    expect(buildFlowEditorChanges().length).toBe(1);
  });
});
});

describe('messages.test', () => {
const msg = (id: string): ChatMessage => ({ id, role: 'assistant', text: id });

describe('prependOlderMessages (LC-3 backward pagination)', () => {
  it('places the older page before the cached tail, both ascending', () => {
    const cached = [msg('m3'), msg('m4')];
    const older = [msg('m1'), msg('m2')];
    expect(prependOlderMessages(cached, older).map((m) => m.id)).toEqual(['m1', 'm2', 'm3', 'm4']);
  });

  it('dedupes boundary messages the cursor race re-delivered', () => {
    const cached = [msg('m2'), msg('m3')];
    const older = [msg('m1'), msg('m2')];
    expect(prependOlderMessages(cached, older).map((m) => m.id)).toEqual(['m1', 'm2', 'm3']);
  });

  it('empty older page and empty cache are no-ops', () => {
    const cached = [msg('m1')];
    expect(prependOlderMessages(cached, [])).toEqual(cached);
    expect(prependOlderMessages([], [msg('m0')]).map((m) => m.id)).toEqual(['m0']);
  });
});

describe('ConversationSummary.context_key', () => {
  it('optional + nullable: absent = legacy row, null = general/GATE chat, string = page binding', () => {
    const legacy: ConversationSummary = { id: 'c1', title: null, kind: 'ASSISTANT', updated_at: 't' };
    const gate: ConversationSummary = { id: 'c2', title: null, kind: 'GATE', updated_at: 't', context_key: null };
    const bound: ConversationSummary = { id: 'c3', title: null, kind: 'ASSISTANT', updated_at: 't', context_key: 'run:r-1' };
    expect(legacy.context_key).toBeUndefined();
    expect(gate.context_key).toBeNull();
    expect(bound.context_key).toBe('run:r-1');
  });
});
});

describe('pageContext.test', () => {
describe('deriveAssistantScreen (pure)', () => {
  // Exact routeMeta keys (1:1 with app/shell/routeMeta.ts).
  it.each<[string, AssistantScreen]>([
    ['/overview', AssistantScreen.Overview],
    ['/projects', AssistantScreen.Projects],
    ['/flows', AssistantScreen.Flows],
    ['/flow-editor', AssistantScreen.FlowEditor],
    ['/skills', AssistantScreen.Skills],
    ['/skill-editor', AssistantScreen.SkillEditor],
    ['/subagents', AssistantScreen.Subagents],
    ['/subagent-editor', AssistantScreen.SubagentEditor],
    ['/requests', AssistantScreen.Requests],
    ['/product-pipeline', AssistantScreen.ProductPipeline],
    ['/agent', AssistantScreen.RunLaunch],
    ['/run-launch', AssistantScreen.RunLaunch],
    ['/schedule', AssistantScreen.Schedule],
    ['/run-console', AssistantScreen.RunConsole],
    ['/settings', AssistantScreen.Settings],
    ['/gates-inbox', AssistantScreen.GatesInbox],
    ['/human-gate', AssistantScreen.HumanGate],
    ['/gate-input', AssistantScreen.HumanGate],
    ['/gate-approval', AssistantScreen.HumanGate],
    ['/audit-runtime', AssistantScreen.AuditRuntime],
    ['/audit-agent', AssistantScreen.AuditAgent],
    ['/audit-review', AssistantScreen.AuditReview],
    ['/prompt-package', AssistantScreen.PromptPackage],
    ['/artifacts', AssistantScreen.Artifacts],
    ['/delta-summary', AssistantScreen.DeltaSummary],
    ['/users', AssistantScreen.Users],
    ['/flow-debug', AssistantScreen.FlowDebug],
  ])('exact key %s -> %s', (pathname, screen) => {
    expect(deriveAssistantScreen(pathname)).toBe(screen);
  });

  it('prefix ladder: /skills/:id -> SkillEditor', () => {
    expect(deriveAssistantScreen('/skills/s-1')).toBe(AssistantScreen.SkillEditor);
  });

  it('prefix ladder: /skills/create -> SkillEditor (create mode handled by derivePageContext)', () => {
    expect(deriveAssistantScreen('/skills/create')).toBe(AssistantScreen.SkillEditor);
  });

  it('prefix ladder: /subagents/:id -> SubagentEditor', () => {
    expect(deriveAssistantScreen('/subagents/sub-1')).toBe(AssistantScreen.SubagentEditor);
  });

  it('prefix ladder: /flows/:id -> FlowEditor', () => {
    expect(deriveAssistantScreen('/flows/f-1')).toBe(AssistantScreen.FlowEditor);
  });

  it('prefix ladder: /projects/:id/settings -> ProjectSettings', () => {
    expect(deriveAssistantScreen('/projects/p-1/settings')).toBe(AssistantScreen.ProjectSettings);
  });

  it('removed autonomy routes have no screen mapping', () => {
    expect(deriveAssistantScreen('/projects/p-1/autonomy')).toBe(AssistantScreen.Unknown);
    expect(deriveAssistantScreen('/autonomy')).toBe(AssistantScreen.Unknown);
  });

  it('unknown route -> Unknown', () => {
    expect(deriveAssistantScreen('/does-not-exist')).toBe(AssistantScreen.Unknown);
  });

  it('empty path -> Unknown', () => {
    expect(deriveAssistantScreen('')).toBe(AssistantScreen.Unknown);
  });

  it('project without settings/autonomy seg -> Unknown (no match)', () => {
    expect(deriveAssistantScreen('/projects/p-1')).toBe(AssistantScreen.Unknown);
  });
});

describe('derivePageContext (pure)', () => {
  it('skill editor with id -> edit + SKILL entity', () => {
    expect(derivePageContext('/skills/s-1', '')).toEqual({
      screen: AssistantScreen.SkillEditor,
      route: '/skills/s-1',
      mode: 'edit',
      entity_ids: [{ type: 'SKILL', id: 's-1' }],
    });
  });

  it('skill create -> create mode, no entity id', () => {
    expect(derivePageContext('/skills/create', '')).toEqual({
      screen: AssistantScreen.SkillEditor,
      route: '/skills/create',
      mode: 'create',
      entity_ids: [],
    });
  });

  it('subagent editor with id -> edit + SUBAGENT entity', () => {
    expect(derivePageContext('/subagents/sub-1', '')).toEqual({
      screen: AssistantScreen.SubagentEditor,
      route: '/subagents/sub-1',
      mode: 'edit',
      entity_ids: [{ type: 'SUBAGENT', id: 'sub-1' }],
    });
  });

  it('subagent create -> create mode, no entity id', () => {
    expect(derivePageContext('/subagents/create', '')).toEqual({
      screen: AssistantScreen.SubagentEditor,
      route: '/subagents/create',
      mode: 'create',
      entity_ids: [],
    });
  });

  it('flow editor with id -> edit + FLOW entity', () => {
    expect(derivePageContext('/flows/f-1', '')).toEqual({
      screen: AssistantScreen.FlowEditor,
      route: '/flows/f-1',
      mode: 'edit',
      entity_ids: [{ type: 'FLOW', id: 'f-1' }],
    });
  });

  it('flow create -> create mode, no entity id', () => {
    expect(derivePageContext('/flows/create', '')).toEqual({
      screen: AssistantScreen.FlowEditor,
      route: '/flows/create',
      mode: 'create',
      entity_ids: [],
    });
  });

  it('project settings -> edit + PROJECT entity', () => {
    expect(derivePageContext('/projects/p-1/settings', '')).toEqual({
      screen: AssistantScreen.ProjectSettings,
      route: '/projects/p-1/settings',
      mode: 'edit',
      entity_ids: [{ type: 'PROJECT', id: 'p-1' }],
    });
  });

  it('removed project autonomy route has no PROJECT context', () => {
    expect(derivePageContext('/projects/p-1/autonomy', '')).toEqual({
      screen: AssistantScreen.Unknown,
      route: '/projects/p-1/autonomy',
      mode: 'view',
      entity_ids: [],
    });
  });

  it('overview -> view, no entities', () => {
    expect(derivePageContext('/overview', '')).toEqual({
      screen: AssistantScreen.Overview,
      route: '/overview',
      mode: 'view',
      entity_ids: [],
    });
  });

  it('run-console with runId -> view + RUN entity', () => {
    expect(derivePageContext('/run-console', '?runId=r-1')).toEqual({
      screen: AssistantScreen.RunConsole,
      route: '/run-console',
      mode: 'view',
      entity_ids: [{ type: 'RUN', id: 'r-1' }],
    });
  });

  it('human-gate with runId+gateId -> view + RUN then GATE entities', () => {
    expect(derivePageContext('/human-gate', '?runId=r-1&gateId=g-1')).toEqual({
      screen: AssistantScreen.HumanGate,
      route: '/human-gate',
      mode: 'view',
      entity_ids: [
        { type: 'RUN', id: 'r-1' },
        { type: 'GATE', id: 'g-1' },
      ],
    });
  });

  it('gate-input with gateId -> HumanGate + GATE entity', () => {
    expect(derivePageContext('/gate-input', '?gateId=g-2')).toEqual({
      screen: AssistantScreen.HumanGate,
      route: '/gate-input',
      mode: 'view',
      entity_ids: [{ type: 'GATE', id: 'g-2' }],
    });
  });

  it('flow-debug with flowId -> FlowDebug + FLOW entity', () => {
    expect(derivePageContext('/flow-debug', '?flowId=fl-1')).toEqual({
      screen: AssistantScreen.FlowDebug,
      route: '/flow-debug',
      mode: 'view',
      entity_ids: [{ type: 'FLOW', id: 'fl-1' }],
    });
  });

  it('flow-debug flowId@version split at @ (canonical)', () => {
    expect(derivePageContext('/flow-debug', '?flowId=fl-1@3').entity_ids).toEqual([
      { type: 'FLOW', id: 'fl-1' },
    ]);
  });

  it('flow-debug with runId+flowId -> RUN then FLOW entities', () => {
    expect(derivePageContext('/flow-debug', '?runId=r-2&flowId=fl-2').entity_ids).toEqual([
      { type: 'RUN', id: 'r-2' },
      { type: 'FLOW', id: 'fl-2' },
    ]);
  });

  it('unknown route -> Unknown, view, no entities', () => {
    expect(derivePageContext('/nope', '?runId=r')).toEqual({
      screen: AssistantScreen.Unknown,
      route: '/nope',
      mode: 'view',
      entity_ids: [{ type: 'RUN', id: 'r' }],
    });
  });
});

describe('deriveContextKey (pure)', () => {
  const keyOf = (pathname: string, search = ''): string | null =>
    deriveContextKey(derivePageContext(pathname, search));

  it('GATE beats RUN (?runId + ?gateId)', () => {
    expect(keyOf('/human-gate', '?runId=r-1&gateId=g-1')).toBe('gate:g-1');
  });

  it('bare ?gateId -> gate key', () => {
    expect(keyOf('/gate-input', '?gateId=g-2')).toBe('gate:g-2');
  });

  it('RUN beats FLOW on /flow-debug (?runId + ?flowId)', () => {
    expect(keyOf('/flow-debug', '?runId=r-2&flowId=fl-2')).toBe('run:r-2');
  });

  it('/run-console?runId -> run key', () => {
    expect(keyOf('/run-console', '?runId=r-1')).toBe('run:r-1');
  });

  it('empty /run-console -> screen key', () => {
    expect(keyOf('/run-console')).toBe('screen:RUN_CONSOLE');
  });

  it('/flows/:id -> flow-editor key', () => {
    expect(keyOf('/flows/f-1')).toBe('flow-editor:f-1');
  });

  it('/flows/create -> screen key (create mode, no entity)', () => {
    expect(keyOf('/flows/create')).toBe('screen:FLOW_EDITOR');
  });

  it('/flow-debug?flowId -> flow-debug key', () => {
    expect(keyOf('/flow-debug', '?flowId=fl-1')).toBe('flow-debug:fl-1');
  });

  it('flowId@version strips the @version part', () => {
    expect(keyOf('/flow-debug', '?flowId=fl-1@3')).toBe('flow-debug:fl-1');
  });

  it('/skills/:id -> skill-editor key', () => {
    expect(keyOf('/skills/s-1')).toBe('skill-editor:s-1');
  });

  it('/skills/create -> screen key (create mode, no entity)', () => {
    expect(keyOf('/skills/create')).toBe('screen:SKILL_EDITOR');
  });

  it('/subagents/:id -> subagent-editor key', () => {
    expect(keyOf('/subagents/sub-1')).toBe('subagent-editor:sub-1');
  });

  it('/projects/:id/settings -> project-settings key', () => {
    expect(keyOf('/projects/p-1/settings')).toBe('project-settings:p-1');
  });

  it('removed autonomy route has no conversation key', () => {
    expect(keyOf('/projects/p-1/autonomy')).toBeNull();
  });

  it('/projects list -> screen key', () => {
    expect(keyOf('/projects')).toBe('screen:PROJECTS');
  });

  it('/overview -> screen key', () => {
    expect(keyOf('/overview')).toBe('screen:OVERVIEW');
  });

  it('unknown screen -> null (general chat)', () => {
    expect(keyOf('/nope')).toBeNull();
  });

  it('runId on an unknown screen still binds the run (entity beats screen fallback)', () => {
    expect(keyOf('/nope', '?runId=r-9')).toBe('run:r-9');
  });
});


describe('analytics autonomy context', () => {
  it('keeps existing project conversations and separates projects', () => {
    const first = derivePageContext('/analytics', '?tab=autonomy&project_id=p1&period=7d');
    const second = derivePageContext('/analytics', '?tab=autonomy&project_id=p2&period=90d');
    expect(first.screen).toBe(AssistantScreen.Autonomy);
    expect(first.entity_ids).toEqual([{ type: 'PROJECT', id: 'p1' }]);
    expect(first).toMatchObject({ tab: '7d', mode: 'view' });
    expect(deriveContextKey(first)).toBe('project-autonomy:p1');
    expect(deriveContextKey(second)).toBe('project-autonomy:p2');
    expect(deriveContextKey(derivePageContext('/analytics', '?tab=teams&project_id=p1'))).toBe('screen:ANALYTICS');
  });
});
});

describe('proposalStore.test', () => {
const wireProposal = (overrides: Record<string, unknown> = {}): Record<string, unknown> => ({
  id: 'p-1',
  conversation_id: 'c-1',
  type: 'flow_edit',
  title: 'Add retry',
  description: 'Adds a retry policy',
  payload: { flowId: 'f-1', yaml: 'id: f-1\nnodes:\n  - id: n1\n' },
  status: 'PENDING',
  created_at: '2026-08-14T10:00:00Z',
  ...overrides,
});

describe('parseAssistantProposal (wire normalization)', () => {
  it('maps snake_case wire fields to the domain shape', () => {
    expect(parseAssistantProposal(wireProposal())).toEqual({
      id: 'p-1',
      conversationId: 'c-1',
      type: 'flow_edit',
      title: 'Add retry',
      description: 'Adds a retry policy',
      payload: { flowId: 'f-1', yaml: 'id: f-1\nnodes:\n  - id: n1\n' },
      status: 'PENDING',
      createdAt: '2026-08-14T10:00:00Z',
    });
  });

  it('tolerates missing description/payload/created_at', () => {
    const parsed = parseAssistantProposal({
      id: 'p-2',
      conversation_id: 'c-1',
      type: 'flow_edit',
      title: 'T',
      status: 'ACCEPTED',
    });
    expect(parsed?.description).toBeNull();
    expect(parsed?.payload).toEqual({});
    expect(parsed?.createdAt).toBe('');
  });

  it('rejects malformed rows (no id / bad status / not an object)', () => {
    expect(parseAssistantProposal(null)).toBeNull();
    expect(parseAssistantProposal('x')).toBeNull();
    expect(parseAssistantProposal(wireProposal({ id: '' }))).toBeNull();
    expect(parseAssistantProposal(wireProposal({ status: 'MAYBE' }))).toBeNull();
    expect(parseAssistantProposal(wireProposal({ payload: ['array'] }))).not.toBeNull();
  });
});

describe('flowEditPayloadOf', () => {
  it('extracts flowId+yaml for flow_edit', () => {
    const p = parseAssistantProposal(wireProposal());
    expect(flowEditPayloadOf(p!)).toEqual({
      flowId: 'f-1',
      yaml: 'id: f-1\nnodes:\n  - id: n1\n',
    });
  });

  it('null for other types or malformed payload', () => {
    // unknown kinds are rejected by the parser (mirrors the backend enum)
    expect(parseAssistantProposal(wireProposal({ type: 'note' }))).toBeNull();
    const noYaml = parseAssistantProposal(wireProposal({ payload: { flowId: 'f-1' } }))!;
    expect(flowEditPayloadOf(noYaml)).toBeNull();
    expect(FLOW_EDIT_TYPE).toBe('flow_edit');
  });

  it('parses a delta, with endLine 0 = insertion at the top (backend contract)', () => {
    const deltaOf = (delta: Record<string, unknown>) =>
      parseAssistantProposal(wireProposal({ payload: { flowId: 'f-1', delta } }))!;
    expect(flowEditPayloadOf(deltaOf({ startLine: 1, endLine: 0, content: '# top', baseLineCount: 7 })))
      .toEqual({ flowId: 'f-1', delta: { startLine: 1, endLine: 0, content: '# top', baseLineCount: 7 } });
    expect(flowEditPayloadOf(deltaOf({ startLine: 3, content: 'x', baseLineCount: 7 })))
      .toEqual({ flowId: 'f-1', delta: { startLine: 3, content: 'x', baseLineCount: 7 } });
    expect(flowEditPayloadOf(deltaOf({ startLine: 1, endLine: 1.5, content: 'x', baseLineCount: 7 }))).toBeNull();
    expect(flowEditPayloadOf(deltaOf({ startLine: 0, content: 'x', baseLineCount: 7 }))).toBeNull();
    expect(flowEditPayloadOf(deltaOf({ startLine: 1, content: 'x' }))).toBeNull();
  });
});

describe('proposal store', () => {
  beforeEach(() => {
    resetAssistantProposals();
  });

  it('upsert is idempotent by id and notifies subscribers', () => {
    const seen: string[][] = [];
    const unsubscribe = subscribeAssistantProposals(() => {
      seen.push(getAssistantProposals().map((p) => p.id));
    });
    upsertAssistantProposal(parseAssistantProposal(wireProposal())!);
    upsertAssistantProposal(parseAssistantProposal(wireProposal({ status: 'ACCEPTED' }))!);
    expect(getAssistantProposals()).toHaveLength(1);
    expect(getAssistantProposals()[0]!.status).toBe('ACCEPTED');
    expect(seen).toEqual([['p-1'], ['p-1']]);
    unsubscribe();
    upsertAssistantProposal(parseAssistantProposal(wireProposal({ id: 'p-9' }))!);
    expect(seen).toHaveLength(2);
  });

  it('snapshot is referentially stable until a mutation', () => {
    upsertAssistantProposal(parseAssistantProposal(wireProposal())!);
    const before = getAssistantProposals();
    const unsubscribe = subscribeAssistantProposals(() => {});
    expect(getAssistantProposals()).toBe(before);
    unsubscribe();
  });

  it('markAssistantProposalDecided ignores unknown ids and no-op statuses', () => {
    markAssistantProposalDecided('missing', 'DECLINED');
    expect(getAssistantProposals()).toEqual([]);
    upsertAssistantProposal(parseAssistantProposal(wireProposal())!);
    markAssistantProposalDecided('p-1', 'PENDING');
    expect(getAssistantProposals()[0]!.status).toBe('PENDING');
    markAssistantProposalDecided('p-1', 'DECLINED');
    expect(getAssistantProposals()[0]!.status).toBe('DECLINED');
  });

  it('dismiss removes the record', () => {
    upsertAssistantProposal(parseAssistantProposal(wireProposal())!);
    dismissAssistantProposal('p-1');
    expect(getAssistantProposals()).toEqual([]);
  });

  it('caps the store at the newest 20 records', () => {
    for (let i = 0; i < 25; i += 1) {
      upsertAssistantProposal(
        parseAssistantProposal(
          wireProposal({ id: `p-${i}`, created_at: `2026-08-14T10:00:${String(i).padStart(2, '0')}Z` }),
        )!,
      );
    }
    const ids = getAssistantProposals().map((p) => p.id);
    expect(ids).toHaveLength(20);
    expect(ids[0]).toBe('p-5');
    expect(ids[19]).toBe('p-24');
  });
});
});

describe('routeMeta.parity.test', () => {
/**
 * routeMeta ↔ ROUTE_SCREEN_MAP parity (#23). routeMeta (@app/shell) is the app's
 * route registry; ROUTE_SCREEN_MAP (assistant/model) is the route→AssistantScreen
 * contract. They must stay 1:1 so a route added to the shell never silently
 * degrades to UNKNOWN in the assistant prompt, and an assistant mapping never
 * references a route the shell no longer mounts.
 *
 * (The two maps cannot be merged into one without an import cycle — routeMeta
 * would need AssistantScreen from the assistant domain, and the assistant model
 * would read it back from @app/shell. This test is the single-source guard.)
 */
describe('routeMeta ↔ ROUTE_SCREEN_MAP parity (#23)', () => {
  const routeKeys = Object.keys(routeMeta).sort();
  const screenKeys = Object.keys(ROUTE_SCREEN_MAP).sort();

  it('every routeMeta route has an assistant screen mapping', () => {
    const missing = routeKeys.filter((k) => !(k in ROUTE_SCREEN_MAP));
    expect(missing, `routes without a screen: ${missing.join(', ')}`).toEqual([]);
  });

  it('no assistant screen mapping references a route absent from routeMeta', () => {
    const orphan = screenKeys.filter((k) => !(k in routeMeta));
    expect(orphan, `orphan screen routes: ${orphan.join(', ')}`).toEqual([]);
  });

  it('route sets are identical (no drift)', () => {
    expect(screenKeys).toEqual(routeKeys);
  });

  it('every routeMeta route resolves to a non-UNKNOWN screen', () => {
    const unknown = routeKeys.filter((k) => deriveAssistantScreen(k) === AssistantScreen.Unknown);
    expect(unknown, `UNKNOWN screens: ${unknown.join(', ')}`).toEqual([]);
  });
});

/**
 * Pin the canonical AssistantScreen enum values (#23 contract half). The other
 * half — Java↔TS codegen — is tracked separately (build-step owner); this at
 * least makes any FE-side rename/removal an explicit, visible break.
 */
describe('AssistantScreen enum is stable', () => {
  it('exposes the canonical 29 values (UNKNOWN included)', () => {
    const expected = [
      'OVERVIEW', 'ANALYTICS', 'PROJECTS', 'PROJECT_SETTINGS', 'AUTONOMY', 'FLOWS',
      'FLOW_EDITOR', 'FLOW_DEBUG', 'SKILLS', 'SKILL_EDITOR', 'SUBAGENTS',
      'SUBAGENT_EDITOR', 'REQUESTS', 'BENCHMARK', 'PRODUCT_PIPELINE', 'RUN_LAUNCH',
      'SCHEDULE', 'RUN_CONSOLE', 'GATES_INBOX', 'HUMAN_GATE', 'AUDIT_RUNTIME',
      'AUDIT_AGENT', 'AUDIT_REVIEW', 'PROMPT_PACKAGE', 'ARTIFACTS',
      'DELTA_SUMMARY', 'SETTINGS', 'USERS',
      'UNKNOWN',
    ];
    const values = Object.values(AssistantScreen);
    // Order-insensitive: a cosmetic enum reorder is not a contract change, but a
    // rename/removal/cardinality change is. Pin membership + size, not order.
    expect(values).toHaveLength(expected.length);
    expect([...values].sort()).toEqual([...expected].sort());
  });
});
});
