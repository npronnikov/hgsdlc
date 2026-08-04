/**
 * Типы домена benchmark/lab. Сюда вынесены контракты, которыми обмениваются слои
 * model / api / hooks / ui кластера.
 *
 * Источник: frontend/src/pages/BenchmarkLab.jsx (1899L) + frontend/src/utils/benchmarkLabFormat.js.
 * Типы ослаблены намеренно (AnyRecord) — бэкенд присылает разворачиваемую run-модель,
 * аналогично @domains/runtime/run-detail/model/types.ts.
 */

/* eslint-disable @typescript-eslint/no-explicit-any */

/** Универсальный «развёрнутый» объект. Бэкенд (cases/runs/versions/...) присылает
 *  полупроизвольную структуру, поэтому на границе домена тип намеренно ослаблен. */
export type AnyRecord = Record<string, any>;

// ───────── Case ─────────

/** Bench case (развёрнутая модель с бэка /benchmark/cases/:id). */
export interface LabBenchCase {
  id: string;
  name?: string | null;
  instruction?: string | null;
  project_id?: string | null;
  artifact_type?: string | null;
  artifact_id?: string | null;
  artifact_id_b?: string | null;
  created_at?: string | null;
  [key: string]: unknown;
}

// ───────── Run ─────────

/** Run Benchmark (развёрнутая модель с бэка /benchmark/runs/:id). */
export interface LabBenchRun {
  id: string;
  case_id?: string;
  status?: string;
  artifact_type?: string | null;
  artifact_id?: string | null;
  artifact_id_b?: string | null;
  artifact_version_id?: string | null;
  artifact_version_id_b?: string | null;
  run_a_id?: string | null;
  run_b_id?: string | null;
  source_run_id?: string | null;
  coding_agent?: string | null;
  project_id?: string | null;
  instruction?: string | null;
  review_comment?: string | null;
  human_verdict?: string | null;
  line_comments_json?: string | null;
  decision_scores_json?: unknown;
  created_at?: string | null;
  completed_at?: string | null;
  [key: string]: unknown;
}

// ───────── Project / Settings ─────────

export interface LabProjectRef {
  id: string;
  name?: string;
  repositories?: Array<{ repo_url?: string; default_branch?: string } | AnyRecord> | null;
  [key: string]: unknown;
}

// ───────── Artifact / Version ─────────

/** Version скилла (список /skills/:id/versions). */
export interface LabSkillVersion {
  version_id?: string;
  version?: string;
  version_display?: string;
  version_label?: string;
  canonical_name?: string;
  status?: string;
  resource_version?: number;
  [key: string]: unknown;
}

/** Мета скилла, который сейчас открыт в редакторе (ответ /skills/:id). */
export interface LabArtifactMeta {
  name?: string;
  description?: string;
  skill_markdown?: string;
  skill_id?: string;
  coding_agent?: string;
  team_code?: string;
  platform_code?: string;
  tags?: unknown[];
  skill_kind?: string;
  scope?: string;
  lifecycle_status?: string;
  forked_from?: string | null;
  version?: string;
  resource_version?: number;
  [key: string]: unknown;
}

// ───────── File comparison (Results tab) ─────────

/** Запись о файле из /benchmark/runs/:id/file-comparison. */
export interface LabResultFile {
  path: string;
  exists_a?: boolean;
  exists_b?: boolean;
  content_a?: string;
  content_b?: string;
  binary_a?: boolean;
  binary_b?: boolean;
  size_bytes_a?: number;
  size_bytes_b?: number;
  status_a?: string;
  status_b?: string;
  [key: string]: unknown;
}

/** Узел дерева файлов Results-таба. */
export interface LabFileTreeNode {
  key: string;
  title: string;
  children?: LabFileTreeNode[];
  isLeaf?: boolean;
}

// ───────── Line comments ─────────

/** Линейный комментарий на файле в Results-табе. */
export interface LabLineComment {
  id: string;
  benchmark_run_id: string | null;
  run_id: string | null;
  path: string;
  side: 'A' | 'B';
  line: number;
  text: string;
  created_at?: string;
  [key: string]: unknown;
}

/** Драфт линейного комментария (Modal правки). */
export interface LabLineCommentDraft {
  id: string | null;
  benchmark_run_id: string | null;
  run_id: string | null;
  path: string;
  side: 'A' | 'B';
  line: number;
  text: string;
}

/** Контекстное меню в Results-редакторе (right-click по линии). */
export interface LabContextMenuState {
  open: boolean;
  x: number;
  y: number;
  side: 'A' | 'B' | null;
  line: number | null;
  path: string | null;
}

// ───────── Payloads ─────────

export interface StartLabRunPayload {
  case_id: string;
  instruction_override?: string | null;
  project_id_override?: string | null;
  coding_agent?: string | null;
  artifact_version_id_override?: string | null;
  artifact_version_id_b_override?: string | null;
}

export interface SaveSkillDraftPayload {
  name?: string;
  description?: string;
  skill_id?: string;
  coding_agent?: string;
  team_code?: string;
  platform_code?: string;
  tags?: unknown[];
  skill_kind?: string;
  scope?: string;
  lifecycle_status?: string;
  forked_from?: string;
  files: Array<{ path: string; text_content: string; is_executable: boolean }>;
  publish: boolean;
  release: boolean;
  base_version?: string;
  resource_version?: number;
  [key: string]: unknown;
}

export interface SubmitLabVerdictPayload {
  verdict: string;
  review_comment?: string | null;
  line_comments_json: string;
  decision_scores_json?: unknown;
}

// ───────── Tabs / Panels ─────────

/** Ключи боковых панелей Lab (соответствуют BENCHMARK_LAB_PANELS v1). */
export type LabPanelKey = 'versions' | 'runs' | 'workbench' | 'info' | 'verdict';

/** Ключи табов центральной (workbench) панели. */
export type LabCenterTabKey = 'graph' | 'results' | 'edit-a' | 'edit-b';

/** Сторона A/B для редакторов и file comparison. */
export type LabSide = 'A' | 'B';

/** Запись версии в Versions-табе (нормализованная). */
export interface LabVersionEntry {
  key: string;
  label: string;
  status: string;
}

/** Группа линейных комментариев (для Collapse в Verdict-дровере). */
export interface LabCommentGroup {
  key: string;
  side: LabSide;
  path: string;
  runRef: string;
  comments: LabLineComment[];
}

/** Результат сохранения скилл-драфта. */
export type SaveSkillDraftResult = LabArtifactMeta;
