/**
 * Flat page-context DTO for the in-app assistant (v1 redesign).
 *
 * One DTO — {@link ChatContext} — carries the user message plus the page
 * context the backend inlines into the prompt. The frontend "floor" derives
 * it purely from the current URL (the overlay is rendered as a sibling of
 * AppShell, so useParams resolves nothing — every id comes from
 * useLocation). NO React/api import here: model stays pure (05-decision §5.6).
 *
 * The AssistantScreen names are the CANONICAL contract — identical on both
 * sides, no branching on value, round-trip only. Backend fromString is
 * lenient (unknown/blank -> UNKNOWN, never throws).
 */

export enum AssistantScreen {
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

export interface ChatChange {
  entity: EntityId;
  baseVersion?: number;
  /** Opaque JSON diff — the backend decides the shape; frontend ships [] in v1. */
  changes: unknown;
  dirtyFields?: string[];
  valid?: boolean;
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
}

/**
 * URL-derived page context — the shape {@link buildChatContext} consumes.
 * `mode` is always populated in practice (view default); kept optional in the
 * type so callers that only read a subset stay valid.
 */
export interface DerivedPageContext {
  screen: AssistantScreen;
  route: string;
  mode?: 'view' | 'edit' | 'create';
  entity_ids: EntityId[];
}

/**
 * Exact routeMeta-keyed table (1:1 with app/shell/routeMeta.ts). Dynamic
 * editor/:id routes are resolved by the prefix ladder below — they have no
 * static key in routeMeta. gate-input/gate-approval collapse onto HumanGate.
 */
const EXACT_SCREEN: Record<string, AssistantScreen> = {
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
  '/autonomy': AssistantScreen.Autonomy,
  '/delta-summary': AssistantScreen.DeltaSummary,
  '/users': AssistantScreen.Users,
  '/flow-debug': AssistantScreen.FlowDebug,
};

/**
 * PURE: pathname -> AssistantScreen. Exact routeMeta keys first, then the
 * prefix ladder for the dynamic editor/debug sub-routes, else UNKNOWN.
 */
export function deriveAssistantScreen(pathname: string): AssistantScreen {
  const exact = EXACT_SCREEN[pathname];
  if (exact) return exact;

  if (pathname.startsWith('/skills/')) return AssistantScreen.SkillEditor;
  if (pathname.startsWith('/subagents/')) return AssistantScreen.SubagentEditor;
  if (pathname.startsWith('/flows/')) return AssistantScreen.FlowEditor;
  if (pathname.startsWith('/benchmark/')) return AssistantScreen.BenchmarkLab;
  if (/^\/projects\/[^/]+\/settings$/.test(pathname)) return AssistantScreen.ProjectSettings;
  if (/^\/projects\/[^/]+\/autonomy$/.test(pathname)) return AssistantScreen.Autonomy;

  return AssistantScreen.Unknown;
}

/**
 * PURE: (pathname, search) -> page context. Mirrors AppShell's URL parsing
 * (AppShell.tsx:120-139): editor ids come from pathname SEG2, run/gate ids
 * from query params, flow-debug's flowId from `?flowId=` (split at `@`).
 *
 * Entity-id types the floor emits: SKILL/SUBAGENT/FLOW/PROJECT/BENCHMARK_CASE
 * (editor pages), RUN (run-scoped query), GATE (human-gate query). "create"
 * and "lab" path segments are route keywords, NOT ids -> excluded. The floor
 * does NOT emit NODE_LOG/AUDIT (no separate entity_id fetch paths).
 */
export function derivePageContext(pathname: string, search: string): DerivedPageContext {
  const screen = deriveAssistantScreen(pathname);
  const params = new URLSearchParams(search);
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
  } else if (root === 'projects' && seg2 && (seg3 === 'settings' || seg3 === 'autonomy')) {
    mode = 'edit';
    entity_ids.push({ type: 'PROJECT', id: seg2 });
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

  return { screen, route: pathname, mode, entity_ids };
}
