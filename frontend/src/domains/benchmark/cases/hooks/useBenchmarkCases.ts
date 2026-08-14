/**
 * useBenchmarkCases — state-хук для BenchmarkPage. Изолирует загрузку, фильтрацию, сортировку
 * кейсов/ранов/проектов/skills + создание кейса/старт рана. UI — презентационный.
 *
 * Порт дословный из state-блока pages/Benchmark.jsx (load, handleCreateCase, handleDeleteCase,
 * handleStartRun, runsByCaseId, latestRunByCaseId, rows, statusOptions, stats).
 */

import { useCallback, useEffect, useMemo, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import { normalizeCodingAgent } from '@shared/lib/normalizeCodingAgent';
import {
  type BenchCase,
  type BenchRun,
  type ProjectRef,
  type SkillRef,
  type CreateCasePayload,
  type StartRunPayload,
  listCases,
  listLabRuns,
  listProjects,
  listSkills,
  getRuntimeSettings,
  deleteCase as apiDeleteCase,
  createCase as apiCreateCase,
  startRun as apiStartRun,
} from '../api';
import { benchmarkLabPath } from '../../lib';

const RUNS_PREVIEW_LIMIT = 2;
const SORT_OPTIONS = [
  { value: 'activity_desc', labelKey: 'benchmark.sortLatestActivity' },
  { value: 'status_asc', labelKey: 'benchmark.sortRunStatus' },
  { value: 'created_desc', labelKey: 'benchmark.sortCreatedNewest' },
] as const;
type SortOption = { value: string; label: string };
const SORT_DEFAULT = 'activity_desc';

function normalizeOptional(value: string | null): string | null {
  const normalized = String(value || '').trim();
  return normalized || null;
}

function parseSortMode(value: string | null | undefined): string {
  const normalized = normalizeOptional(value ?? null);
  return SORT_OPTIONS.some((opt) => opt.value === normalized) ? (normalized as string) : SORT_DEFAULT;
}

interface BenchmarkFilters {
  searchText: string;
  statusFilter: string | null;
  sortMode: string;
}

function parseBenchmarkFiltersFromSearchParams(params: URLSearchParams): BenchmarkFilters {
  return {
    searchText: params.get('search') || '',
    statusFilter: normalizeOptional(params.get('status')),
    sortMode: parseSortMode(params.get('sort')),
  };
}

function buildBenchmarkSearchParams({
  searchText,
  statusFilter,
  sortMode,
}: BenchmarkFilters): URLSearchParams {
  const params = new URLSearchParams();
  if (searchText.trim()) params.set('search', searchText.trim());
  if (statusFilter) params.set('status', statusFilter);
  if (sortMode && sortMode !== SORT_DEFAULT) params.set('sort', sortMode);
  return params;
}

// Реэкспорт канона из shared (раньше была локальная копия — дубль).
export { normalizeCodingAgent };

function toTime(value: unknown): number {
  const parsed = Date.parse(String(value || ''));
  return Number.isNaN(parsed) ? 0 : parsed;
}

export interface BenchmarkCasesState {
  cases: BenchCase[];
  runs: BenchRun[];
  projects: ProjectRef[];
  skills: SkillRef[];
  runtimeCodingAgent: string | null;
  loading: boolean;
  searchText: string;
  statusFilter: string | null;
  sortMode: string;
  setSearchText: (value: string) => void;
  setStatusFilter: (value: string | null) => void;
  setSortMode: (value: string) => void;
  sortOptions: SortOption[];
  runsByCaseId: Record<string, BenchRun[]>;
  latestRunByCaseId: Record<string, BenchRun | null>;
  rows: BenchCase[];
  statusOptions: { value: string; label: string }[];
  stats: { cases: number; running: number; waiting: number; completed: number };
  load: () => Promise<void>;
  createCase: (payload: CreateCasePayload, selectedAgent: string | null) => Promise<void>;
  deleteCase: (caseId: string) => Promise<void>;
  startRun: (
    payload: StartRunPayload,
    selectedAgent: string | null,
    caseId: string,
  ) => Promise<void>;
}

export function useBenchmarkCases(): BenchmarkCasesState {
  const [searchParams, setSearchParams] = useSearchParams();
  const navigate = useNavigate();
  const { t } = useTranslation();
  const initialFilters = useMemo(
    () => parseBenchmarkFiltersFromSearchParams(searchParams),
    [searchParams],
  );

  const [cases, setCases] = useState<BenchCase[]>([]);
  const [runs, setRuns] = useState<BenchRun[]>([]);
  const [projects, setProjects] = useState<ProjectRef[]>([]);
  const [skills, setSkills] = useState<SkillRef[]>([]);
  const [runtimeCodingAgent, setRuntimeCodingAgent] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  const [searchText, setSearchText] = useState(initialFilters.searchText);
  const [statusFilter, setStatusFilter] = useState<string | null>(initialFilters.statusFilter);
  const [sortMode, setSortMode] = useState(initialFilters.sortMode);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const [casesData, runsData, projectsData, settingsData, skillsData] = await Promise.all([
        listCases(),
        listLabRuns(),
        listProjects(),
        getRuntimeSettings(),
        listSkills(),
      ]);
      setCases(casesData);
      setRuns(runsData);
      setProjects(projectsData);
      setRuntimeCodingAgent(normalizeCodingAgent(settingsData?.coding_agent));
      setSkills(skillsData);
    } catch (err) {
      message.errorFrom(err as Error, t('benchmark.toastDataLoadFailed'));
    } finally {
      setLoading(false);
    }
  }, [t]);

  useEffect(() => {
    load();
  }, [load]);

  useEffect(() => {
    const parsed = parseBenchmarkFiltersFromSearchParams(searchParams);
    setSearchText((prev) => (prev === parsed.searchText ? prev : parsed.searchText));
    setStatusFilter((prev) => (prev === parsed.statusFilter ? prev : parsed.statusFilter));
    setSortMode((prev) => (prev === parsed.sortMode ? prev : parsed.sortMode));
  }, [searchParams]);

  useEffect(() => {
    const nextParams = buildBenchmarkSearchParams({ searchText, statusFilter, sortMode });
    if (nextParams.toString() !== searchParams.toString()) {
      setSearchParams(nextParams, { replace: true });
    }
  }, [searchText, statusFilter, sortMode, searchParams, setSearchParams]);

  const projectName = useCallback(
    (id: string) => projects.find((p) => p.id === id)?.name || id,
    [projects],
  );

  const runsByCaseId = useMemo(() => {
    const map: Record<string, BenchRun[]> = {};
    for (const r of runs) {
      const list = map[r.case_id] ?? (map[r.case_id] = []);
      list.push(r);
    }
    Object.keys(map).forEach((caseId) => {
      const list = map[caseId];
      if (list) {
        list.sort((a, b) =>
          String(b.created_at || '').localeCompare(String(a.created_at || '')),
        );
      }
    });
    return map;
  }, [runs]);

  const latestRunByCaseId = useMemo(() => {
    const map: Record<string, BenchRun | null> = {};
    Object.keys(runsByCaseId).forEach((caseId) => {
      map[caseId] = runsByCaseId[caseId]?.[0] || null;
    });
    return map;
  }, [runsByCaseId]);

  const rows = useMemo(() => {
    const q = searchText.trim().toLowerCase();
    const filtered = cases.filter((bc) => {
      if (statusFilter) {
        const caseRuns = runsByCaseId[bc.id] || [];
        if (!caseRuns.some((r) => r.status === statusFilter)) return false;
      }
      if (!q) return true;
      return [
        bc.name,
        bc.instruction,
        bc.artifact_id,
        bc.artifact_id_b,
        bc.artifact_type,
        projectName(bc.project_id || ''),
      ]
        .filter(Boolean)
        .join(' ')
        .toLowerCase()
        .includes(q);
    });
    return filtered.sort((a, b) => {
      const latestA = latestRunByCaseId[a.id];
      const latestB = latestRunByCaseId[b.id];
      const activityA = Math.max(toTime(latestA?.created_at), toTime(a.created_at));
      const activityB = Math.max(toTime(latestB?.created_at), toTime(b.created_at));
      if (sortMode === 'status_asc') {
        const statusA = String(latestA?.status || '').toLowerCase();
        const statusB = String(latestB?.status || '').toLowerCase();
        const byStatus = statusA.localeCompare(statusB);
        if (byStatus !== 0) return byStatus;
        return activityB - activityA;
      }
      if (sortMode === 'created_desc') {
        return toTime(b.created_at) - toTime(a.created_at);
      }
      return activityB - activityA;
    });
  }, [cases, searchText, statusFilter, runsByCaseId, latestRunByCaseId, sortMode, projectName]);

  const statusOptions = useMemo(() => {
    const set = new Set(runs.map((r) => r.status).filter(Boolean) as string[]);
    return Array.from(set).map((v) => ({ value: v, label: formatStatus(v) }));
  }, [runs]);

  const stats = useMemo(
    () => ({
      cases: cases.length,
      running: runs.filter((r) => r.status === 'RUNNING').length,
      waiting: runs.filter((r) => r.status === 'WAITING_COMPARISON').length,
      completed: runs.filter((r) => r.status === 'COMPLETED').length,
    }),
    [cases, runs],
  );

  const sortOptions = useMemo<SortOption[]>(
    () => SORT_OPTIONS.map((opt) => ({ value: opt.value, label: t(opt.labelKey) })),
    [t],
  );

  const createCase = useCallback(
    async (payload: CreateCasePayload, selectedAgent: string | null) => {
      await apiCreateCase(payload);
      message.success(t('benchmark.toastCaseCreated'));
      if (payload.artifact_type && selectedAgent && runtimeCodingAgent && selectedAgent !== runtimeCodingAgent) {
        message.warning({
          message: 'CODING_AGENT_MISMATCH',
          description: t('benchmark.codingAgentMismatchCase', { runtime: runtimeCodingAgent, selected: selectedAgent }),
          duration: 6,
        });
      }
      await load();
    },
    [load, runtimeCodingAgent, t],
  );

  const deleteCase = useCallback(
    async (caseId: string) => {
      try {
        await apiDeleteCase(caseId);
        message.success(t('benchmark.toastCaseDeleted'));
        await load();
      } catch (err) {
        message.errorFrom(err as Error, t('benchmark.toastCaseDeleteFailed'));
      }
    },
    [load, t],
  );

  // ВАЖНО: как и createCase, НЕ проглатываем ошибку API — пробрасываем её наружу,
  // чтобы page-catch (handleStartRun) НЕ закрывал модалку при ошибке (v1-parity:
  // модалка «Start Run» остаётся открытой, пользователь может поправить поля).
  const startRun = useCallback(
    async (
      payload: StartRunPayload,
      selectedAgent: string | null,
      caseId: string,
    ) => {
      await apiStartRun(payload);
      if (selectedAgent && runtimeCodingAgent && selectedAgent !== runtimeCodingAgent) {
        message.warning({
          message: 'CODING_AGENT_MISMATCH',
          description: t('benchmark.codingAgentMismatchRun', { runtime: runtimeCodingAgent, selected: selectedAgent }),
          duration: 6,
        });
      }
      message.success(t('benchmark.toastRunStarted'));
      navigate(benchmarkLabPath(caseId));
    },
    [navigate, runtimeCodingAgent, t],
  );

  return {
    cases,
    runs,
    projects,
    skills,
    runtimeCodingAgent,
    loading,
    searchText,
    statusFilter,
    sortMode,
    setSearchText,
    setStatusFilter,
    setSortMode,
    sortOptions,
    runsByCaseId,
    latestRunByCaseId,
    rows,
    statusOptions,
    stats,
    load,
    createCase,
    deleteCase,
    startRun,
  };
}

function formatStatus(s: string): string {
  return (s || '').replace(/_/g, ' ').replace(/\b\w/g, (c) => c.toUpperCase());
}

export const BENCHMARK_CASES_RUNS_PREVIEW_LIMIT = RUNS_PREVIEW_LIMIT;
