// Pure page-context model (no React/api). AssistantScreen values are the canonical contract with the backend.

export enum AssistantScreen {
  Analytics = 'ANALYTICS',
  Overview = 'OVERVIEW',
  Projects = 'PROJECTS',
  ProjectSettings = 'PROJECT_SETTINGS',
  Autonomy = 'AUTONOMY',
  Flows = 'FLOWS',
  FlowEditor = 'FLOW_EDITOR',
  FlowDebug = 'FLOW_DEBUG',
  Skills = 'SKILLS',
  SkillEditor = 'SKILL_EDITOR',
  Subagents = 'SUBAGENTS',
  SubagentEditor = 'SUBAGENT_EDITOR',
  Requests = 'REQUESTS',
  ProductPipeline = 'PRODUCT_PIPELINE',
  RunLaunch = 'RUN_LAUNCH',
  Schedule = 'SCHEDULE',
  RunConsole = 'RUN_CONSOLE',
  GatesInbox = 'GATES_INBOX',
  HumanGate = 'HUMAN_GATE',
  AuditRuntime = 'AUDIT_RUNTIME',
  AuditAgent = 'AUDIT_AGENT',
  AuditReview = 'AUDIT_REVIEW',
  PromptPackage = 'PROMPT_PACKAGE',
  Artifacts = 'ARTIFACTS',
  DeltaSummary = 'DELTA_SUMMARY',
  Benchmark = 'BENCHMARK',
  BenchmarkLab = 'BENCHMARK_LAB',
  Settings = 'SETTINGS',
  Users = 'USERS',
  Unknown = 'UNKNOWN',
}

export interface EntityId {
  type: string;
  id: string;
  version?: number;
}

/**
 * Live (unsaved) editor state shipped to the assistant. Wire keys are camelCase
 * and must match the backend `ChatChange` record exactly (frontend serializes
 * object keys verbatim; there is no global snake_case strategy).
 */
export interface ChatChange {
  /** Serialized graph the user is currently editing (may be unsaved / invalid). */
  currentYaml?: string | null;
  selectedNodeId?: string | null;
  validationErrors?: string[];
}

export interface ChatModal {
  type: string;
  entityId?: string;
}

export interface ChatUi {
  screen: AssistantScreen;
  route: string;
  mode?: 'view' | 'edit' | 'create';
  tab?: string;
  modal?: ChatModal;
}

export interface ChatContext {
  message: string;
  ui: ChatUi;
  entity_ids: EntityId[];
  changes: ChatChange[];
  /** Selected model for the turn (chat mode); omitted = agent default. */
  model?: string;
}

// URL-derived; mode is optional so subset-readers stay valid.
export interface DerivedPageContext {
  tab?: string;
  screen: AssistantScreen;
  route: string;
  mode?: 'view' | 'edit' | 'create';
  entity_ids: EntityId[];
}

// route→screen contract; routeMeta.parity.test.ts enforces sync with routeMeta (dynamic editor routes use the prefix ladder below).
export const ROUTE_SCREEN_MAP: Record<string, AssistantScreen> = {
  '/analytics': AssistantScreen.Analytics,
  '/overview': AssistantScreen.Overview,
  '/projects': AssistantScreen.Projects,
  '/flows': AssistantScreen.Flows,
  '/flow-editor': AssistantScreen.FlowEditor,
  '/skills': AssistantScreen.Skills,
  '/skill-editor': AssistantScreen.SkillEditor,
  '/subagents': AssistantScreen.Subagents,
  '/subagent-editor': AssistantScreen.SubagentEditor,
  '/benchmark': AssistantScreen.Benchmark,
  '/requests': AssistantScreen.Requests,
  '/product-pipeline': AssistantScreen.ProductPipeline,
  '/run-launch': AssistantScreen.RunLaunch,
  '/schedule': AssistantScreen.Schedule,
  '/run-console': AssistantScreen.RunConsole,
  '/settings': AssistantScreen.Settings,
  '/gates-inbox': AssistantScreen.GatesInbox,
  '/human-gate': AssistantScreen.HumanGate,
  '/gate-input': AssistantScreen.HumanGate,
  '/gate-approval': AssistantScreen.HumanGate,
  '/audit-runtime': AssistantScreen.AuditRuntime,
  '/audit-agent': AssistantScreen.AuditAgent,
  '/audit-review': AssistantScreen.AuditReview,
  '/prompt-package': AssistantScreen.PromptPackage,
  '/artifacts': AssistantScreen.Artifacts,
  '/delta-summary': AssistantScreen.DeltaSummary,
  '/users': AssistantScreen.Users,
  '/flow-debug': AssistantScreen.FlowDebug,
};

// PURE: exact keys first, then the prefix ladder for dynamic sub-routes, else UNKNOWN.
export function deriveAssistantScreen(pathname: string): AssistantScreen {
  const exact = ROUTE_SCREEN_MAP[pathname];
  if (exact) return exact;

  if (pathname.startsWith('/skills/')) return AssistantScreen.SkillEditor;
  if (pathname.startsWith('/subagents/')) return AssistantScreen.SubagentEditor;
  if (pathname.startsWith('/flows/')) return AssistantScreen.FlowEditor;
  if (pathname.startsWith('/benchmark/')) return AssistantScreen.BenchmarkLab;
  if (/^\/projects\/[^/]+\/settings$/.test(pathname)) return AssistantScreen.ProjectSettings;

  return AssistantScreen.Unknown;
}

// PURE: editor ids from pathname SEG2, run/gate from query params; "create"/"lab" are route keywords, not ids.
export function derivePageContext(pathname: string, search: string): DerivedPageContext {
  const params = new URLSearchParams(search);
  const analyticsAutonomy = pathname === '/analytics' && params.get('tab') === 'autonomy';
  const screen = analyticsAutonomy ? AssistantScreen.Autonomy : deriveAssistantScreen(pathname);
  const entity_ids: EntityId[] = [];
  let mode: 'view' | 'edit' | 'create' = 'view';

  const segs = pathname.split('/').filter(Boolean);
  const root = segs[0];
  const seg2 = segs[1];
  const seg3 = segs[2];

  if (root === 'skills') {
    if (seg2 === 'create') mode = 'create';
    else if (seg2) {
      mode = 'edit';
      entity_ids.push({ type: 'SKILL', id: seg2 });
    }
  } else if (root === 'subagents') {
    if (seg2 === 'create') mode = 'create';
    else if (seg2) {
      mode = 'edit';
      entity_ids.push({ type: 'SUBAGENT', id: seg2 });
    }
  } else if (root === 'flows') {
    if (seg2 === 'create') mode = 'create';
    else if (seg2) {
      mode = 'edit';
      entity_ids.push({ type: 'FLOW', id: seg2 });
    }
  } else if (root === 'benchmark') {
    // /benchmark/:caseId canonical; /benchmark/lab/:caseId is a legacy redirect,
    // so 'lab'/'create' are route keywords, not ids.
    if (seg2 && seg2 !== 'lab' && seg2 !== 'create') {
      mode = 'edit';
      entity_ids.push({ type: 'BENCHMARK_CASE', id: seg2 });
    }
  } else if (root === 'projects' && seg2 && seg3 === 'settings') {
    mode = 'edit';
    entity_ids.push({ type: 'PROJECT', id: seg2 });
  }

  if (analyticsAutonomy && params.get('project_id')) {
    entity_ids.push({ type: 'PROJECT', id: params.get('project_id')! });
  }

  const runId = params.get('runId');
  if (runId) entity_ids.push({ type: 'RUN', id: runId });

  const gateId = params.get('gateId');
  if (gateId) entity_ids.push({ type: 'GATE', id: gateId });

  if (pathname === '/flow-debug') {
    const raw = params.get('flowId');
    if (raw) {
      const flowId = raw.split('@')[0];
      if (flowId) entity_ids.push({ type: 'FLOW', id: flowId });
    }
  }

  const period = params.get('period') ?? '30d';
  return { screen, route: pathname, mode, entity_ids,
    ...(analyticsAutonomy ? { tab: ['7d', '30d', '90d'].includes(period) ? period : '30d' } : {}),
  };
}

// PURE: context_key — приоритет GATE > RUN > entity-редактора (по экрану) > screen:{SCREEN};
// UNKNOWN → null (общий чат, туда же попадают все старые чаты с NULL ключа).
export function deriveContextKey(page: DerivedPageContext): string | null {
  const idOf = (type: string): string | undefined =>
    page.entity_ids.find((e) => e.type === type)?.id;

  const gateId = idOf('GATE');
  if (gateId) return `gate:${gateId}`;

  const runId = idOf('RUN');
  if (runId) return `run:${runId}`;

  // flowId на /flow-debug несёт суффикс @version — ключ пинит голый id.
  const flowId = idOf('FLOW')?.split('@')[0];
  if (flowId && page.screen === AssistantScreen.FlowDebug) return `flow-debug:${flowId}`;
  if (flowId && page.screen === AssistantScreen.FlowEditor) return `flow-editor:${flowId}`;

  const skillId = idOf('SKILL');
  if (skillId) return `skill-editor:${skillId}`;

  const subagentId = idOf('SUBAGENT');
  if (subagentId) return `subagent-editor:${subagentId}`;

  const caseId = idOf('BENCHMARK_CASE');
  if (caseId) return `benchmark-lab:${caseId}`;

  const projectId = idOf('PROJECT');
  if (projectId) {
    return page.screen === AssistantScreen.Autonomy
      ? `project-autonomy:${projectId}`
      : `project-settings:${projectId}`;
  }

  if (page.screen === AssistantScreen.Unknown) return null;
  return `screen:${page.screen}`;
}
