import { describe, it, expect } from 'vitest';
import {
  AssistantScreen,
  deriveAssistantScreen,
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
    ['/autonomy', AssistantScreen.Autonomy],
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

  it('prefix ladder: /projects/:id/autonomy -> Autonomy', () => {
    expect(deriveAssistantScreen('/projects/p-1/autonomy')).toBe(AssistantScreen.Autonomy);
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

  it('project autonomy -> edit + PROJECT entity', () => {
    expect(derivePageContext('/projects/p-1/autonomy', '')).toEqual({
      screen: AssistantScreen.Autonomy,
      route: '/projects/p-1/autonomy',
      mode: 'edit',
      entity_ids: [{ type: 'PROJECT', id: 'p-1' }],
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
