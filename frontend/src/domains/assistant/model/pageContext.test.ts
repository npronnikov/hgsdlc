import { describe, it, expect } from 'vitest';
import {
  AssistantScreen,
  deriveAssistantScreen,
  deriveContextKey,
  derivePageContext,
} from './pageContext';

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
    ['/benchmark', AssistantScreen.Benchmark],
    ['/requests', AssistantScreen.Requests],
    ['/product-pipeline', AssistantScreen.ProductPipeline],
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

  it('prefix ladder: /benchmark/:id -> BenchmarkLab', () => {
    expect(deriveAssistantScreen('/benchmark/c-1')).toBe(AssistantScreen.BenchmarkLab);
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

  it('benchmark case -> edit + BENCHMARK_CASE entity', () => {
    expect(derivePageContext('/benchmark/c-1', '')).toEqual({
      screen: AssistantScreen.BenchmarkLab,
      route: '/benchmark/c-1',
      mode: 'edit',
      entity_ids: [{ type: 'BENCHMARK_CASE', id: 'c-1' }],
    });
  });

  it('benchmark legacy lab segment excluded -> view, no entity id', () => {
    expect(derivePageContext('/benchmark/lab/c-1', '')).toEqual({
      screen: AssistantScreen.BenchmarkLab,
      route: '/benchmark/lab/c-1',
      mode: 'view',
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

  it('/benchmark/:caseId -> benchmark-lab key', () => {
    expect(keyOf('/benchmark/c-1')).toBe('benchmark-lab:c-1');
  });

  it('legacy /benchmark/lab/:caseId -> screen key (lab is a route keyword, no entity)', () => {
    expect(keyOf('/benchmark/lab/c-1')).toBe('screen:BENCHMARK_LAB');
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
