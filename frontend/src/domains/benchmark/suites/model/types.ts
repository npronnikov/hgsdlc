/**
 * Зеркало REST DTO бенчмарк-v2 (BUILD_PLAN §5, префикс /api/benchmark).
 * Статусы на проводе — lowercase (как во всём REST платформы: name().toLowerCase()).
 */

export type SuiteStatus = 'running' | 'evaluating' | 'completed' | 'failed' | 'cancelled';
export type CellStatus = 'pending' | 'running' | 'evaluating' | 'done' | 'failed' | 'skipped';
export type GatesMode = 'auto_approve' | 'manual';
export type TaskDiff = 'easy' | 'medium' | 'hard';
export type ExportFormat = 'summary_csv' | 'judge_json';

/** shape хранится как «задачи × кандидаты», печатается «K×M». */
export interface SuiteShape {
  variants: number;
  tasks: number;
}

export interface SuiteVerdict {
  kind: 'win' | 'tie' | 'none';
  /** ordinal кандидата-победителя → GLYPHS/CAND_COLORS. */
  glyphOrdinal: number | null;
  /** «−1.6» — форматированная дельта к эталону (всегда ≤ 0). */
  margin: string | null;
  /** «2/2» — побед/задач. */
  wins: string | null;
  ties: number | null;
  /** «0.0» — расхождение для tie. */
  delta: string | null;
}

/** GET /suites — строка реестра. */
export interface SuiteRow {
  id: string;
  name: string;
  status: SuiteStatus;
  shape: SuiteShape;
  doneCount: number;
  /** выполнено задач по кандидату (длина = K). */
  byCand: number[];
  /** средний балл по кандидату (null = итога нет, judge_failed). */
  avgByCand: Array<number | null>;
  /** по скольким задачам посчитан балл кандидата. */
  nReady: number[];
  verdict: SuiteVerdict | null;
  project: string | null;
  gates: GatesMode;
  judgeFlow: string;
  author: string;
  createdAt: string;
}

/** Кандидат в деталях сюита (config_json.variants[]). */
export interface VariantConfig {
  ordinal: number;
  key: string;
  label: string;
  flow: string;
  version: string;
  model: string | null;
}

/** Задача каталога (GET /projects/{id}/tasks и SuiteDetails.tasks[]). */
export interface TaskDto {
  id: string;
  taskKey: string;
  title: string;
  tags: string[];
  diff: TaskDiff;
}

/** GET /projects/{id}/tasks/{taskId}/reference — файлы эталона (только текстовые). */
export interface ReferenceFiles {
  files: Array<{ name: string; content: string }>;
}

/**
 * Запись вердикта судьи: состав метрик задаёт сам судья, key — по-русски.
 * reason ∈ {no_etalon, run_not_finalized} (judge судьёй не пишется).
 */
export interface JudgeOutRecord {
  key: string;
  score: number | null;
  comment?: string | null;
  reason?: string | null;
  note?: string | null;
  needsHuman?: boolean;
  human?: boolean;
  author?: string | null;
}

export interface CellMetrics {
  tokIn: number;
  tokOut: number;
  tokCached: number;
  durationMs: number;
}

export interface JudgeInfo {
  flow: string;
  runId: string | null;
  cacheHit: boolean;
  failed: boolean;
  tokens: number | null;
}

export interface CellDto {
  id: string;
  taskId: string;
  variantKey: string;
  attempt: number;
  status: CellStatus;
  errorCode: string | null;
  note: string | null;
  runId: string | null;
  judgeOut: JudgeOutRecord[];
  needsHuman: boolean;
  agg: number | null;
  nUnknown: number;
  metrics: CellMetrics | null;
  judge: JudgeInfo;
}

/** GET /suites/{id} — деталь: поля строки реестра + состав и клетки. */
export interface SuiteDetails extends SuiteRow {
  variants: VariantConfig[];
  tasks: TaskDto[];
  cells: CellDto[];
}

/** Кандидат в теле POST /suites (до присвоения ordinal/key сервером). */
export interface VariantCreateInput {
  label: string;
  flowCanonicalName: string;
  flowVersion: string;
  model?: string | null;
}

export interface SuiteCreatePayload {
  name: string;
  projectId: string;
  gates: GatesMode;
  judgeFlow: string;
  variants: VariantCreateInput[];
  taskIds: string[];
}

export interface SuiteListParams {
  status?: SuiteStatus;
  projectId?: string;
}

export interface OverridePayload {
  metricKey: string;
  score: number;
  comment?: string | null;
}

export interface BenchProject {
  id: string;
  name: string;
  tasksCount: number;
}
