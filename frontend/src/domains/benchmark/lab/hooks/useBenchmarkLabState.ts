/**
 * Срез 1/3 useBenchmarkLab: «базовое state» страницы.
 *
 *   - все useState кейса/runs/проектов/settings/selections/loading flags
 *   - форма (instruction/projectId/codingAgent/versionAId/versionBId)
 *   - контент A/B-артефактов (skillContent/artifactMeta/resourceVersion/dirty/savingDraft)
 *   - рефы editor/monaco/decorations/selectedFilePath/runStatus
 *   - перм-версии по run + их restore-эффект
 *   - загрузчики: listCases/listCaseRuns/listProjects/getRuntimeSettings + listSkillVersions +
 *     fetchSkillContent для A/B + getRun + fetchFileComparison + polling
 *   - fullscreen state + workbenchPanelRef + portalContainer
 *
 * Чисто state-слой. Сетевые вызовы делегированы в api/benchmarkLabApi.ts (R5).
 * Run-мутации живут в useBenchmarkRuns; verdict/line-comments — в useBenchmarkVerdict.
 *
 * Тип результата выводится через ReturnType (аналогично useGate/useGateRun): интерфейс слишком
 * велик, чтобы дублировать его, а TS-вывод даёт идентичную точность.
 */

import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message, useThemeMode, getMonacoThemeName, readStoredVisiblePanels, storeVisiblePanels } from '@shared/index';
import {
  type LabArtifactMeta,
  type LabBenchCase,
  type LabBenchRun,
  type LabPanelKey,
  type LabProjectRef,
  type LabResultFile,
  type LabSkillVersion,
  type LabCenterTabKey,
  type LabSide,
  type ResultsFileFilter,
  resolveVersionLabelById,
} from '../model';
import {
  listCases,
  listProjects,
  getRuntimeSettings,
  listCaseRuns,
  getRun,
  fetchFileComparison,
  listSkillVersions,
  fetchSkillContent,
  type BenchCase,
  type ProjectRef,
  type RuntimeSettings,
} from '../api';
import {
  type MonacoEditor,
  type MonacoNS,
  type LoadArtifactArgs,
} from './types';

function resolvePortalContainer(): HTMLElement | null {
  if (typeof document === 'undefined') return null;
  return (document.fullscreenElement as HTMLElement | null) || document.body;
}

function toBenchCase(c: BenchCase | undefined): LabBenchCase | null {
  if (!c) return null;
  return c as unknown as LabBenchCase;
}

type VersionSelections = Record<string, { a: string | null; b: string | null }>;

const LAB_PANEL_KEYS = ['versions', 'runs', 'workbench', 'info', 'verdict'] as const;
const HIDDEN_PANELS_STORAGE_KEY = 'benchmarkLab.hiddenPanels';

export function useBenchmarkLabState(caseId: string | undefined) {
  const { t } = useTranslation();
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);

  const [benchCase, setBenchCase] = useState<LabBenchCase | null>(null);
  const [runs, setRuns] = useState<LabBenchRun[]>([]);
  const [selectedRunId, setSelectedRunId] = useState<string | null>(null);
  const [selectedRun, setSelectedRun] = useState<LabBenchRun | null>(null);
  const [fileComparison, setFileComparison] = useState<LabResultFile[]>([]);
  const [projects, setProjects] = useState<LabProjectRef[]>([]);
  const [runtimeCodingAgent, setRuntimeCodingAgent] = useState<string | null>(null);
  const [versionsA, setVersionsA] = useState<LabSkillVersion[]>([]);
  const [versionsB, setVersionsB] = useState<LabSkillVersion[]>([]);
  const [skillContentA, setSkillContentA] = useState<string | null>(null);
  const [skillContentB, setSkillContentB] = useState<string | null>(null);
  const [resourceVersionA, setResourceVersionA] = useState(0);
  const [resourceVersionB, setResourceVersionB] = useState(0);
  const [artifactMetaA, setArtifactMetaA] = useState<LabArtifactMeta | null>(null);
  const [artifactMetaB, setArtifactMetaB] = useState<LabArtifactMeta | null>(null);
  const [dirtyA, setDirtyA] = useState(false);
  const [dirtyB, setDirtyB] = useState(false);
  const [savingDraftA, setSavingDraftA] = useState(false);
  const [savingDraftB, setSavingDraftB] = useState(false);
  const [loading, setLoading] = useState(false);
  const [centerTab, setCenterTab] = useState<LabCenterTabKey>('graph');
  const [graphArm, setGraphArm] = useState<LabSide>('A');
  const [visiblePanels, setVisiblePanels] = useState<LabPanelKey[]>(() =>
    readStoredVisiblePanels(HIDDEN_PANELS_STORAGE_KEY, LAB_PANEL_KEYS) as LabPanelKey[]);

  useEffect(() => {
    storeVisiblePanels(HIDDEN_PANELS_STORAGE_KEY, LAB_PANEL_KEYS, visiblePanels);
  }, [visiblePanels]);
  const [isWorkbenchFullscreen, setIsWorkbenchFullscreen] = useState(false);
  const [portalContainer, setPortalContainer] = useState<HTMLElement | null>(
    () => resolvePortalContainer(),
  );
  const [configDialogOpen, setConfigDialogOpen] = useState(false);
  const [resultsSelectedFilePath, setResultsSelectedFilePath] = useState<string | null>(null);
  const [resultsFileFilter, setResultsFileFilter] = useState<ResultsFileFilter>('different');

  // Form state
  const [instruction, setInstruction] = useState('');
  const [versionAId, setVersionAId] = useState<string | null>(null);
  const [versionBId, setVersionBId] = useState<string | null>(null);
  const [projectId, setProjectId] = useState<string | null>(null);
  const [codingAgent, setCodingAgent] = useState<string | null>(null);
  const [runVersionSelections, setRunVersionSelections] = useState<VersionSelections>({});

  // Refs
  const workbenchPanelRef = useRef<HTMLDivElement>(null);
  const editorRefs = useRef<{ A: MonacoEditor | null; B: MonacoEditor | null }>({ A: null, B: null });
  const monacoRefs = useRef<{ A: MonacoNS | null; B: MonacoNS | null }>({ A: null, B: null });
  const decorationIdsRef = useRef<{ A: unknown[]; B: unknown[] }>({ A: [], B: [] });
  const selectedFilePathRef = useRef<string | null>(null);
  const runStatusRef = useRef<string>('');

  // ───────── Loaders ─────────

  const loadVersions = useCallback(async (bc: LabBenchCase | null) => {
    if (!bc) return;
    const typeA = bc.artifact_type;
    const idA = bc.artifact_id;
    const idB = bc.artifact_id_b;
    if (typeA === 'SKILL' && idA) {
      try {
        setVersionsA(await listSkillVersions(idA));
      } catch {
        setVersionsA([]);
      }
    } else {
      setVersionsA([]);
    }
    if (typeA === 'SKILL' && idB) {
      try {
        setVersionsB(await listSkillVersions(idB));
      } catch {
        setVersionsB([]);
      }
    } else {
      setVersionsB([]);
    }
  }, []);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const [casesData, runsData, projectsData, settingsData] = await Promise.all([
        listCases(),
        listCaseRuns(caseId as string),
        listProjects(),
        getRuntimeSettings(),
      ]);
      const bc = toBenchCase((casesData as BenchCase[]).find((c) => c.id === caseId));
      setBenchCase(bc);
      const sortedRuns = Array.isArray(runsData)
        ? [...runsData].sort((a, b) =>
          String(b.created_at || '').localeCompare(String(a.created_at || '')),
        )
        : [];
      setRuns(sortedRuns);
      setProjects(projectsData as ProjectRef[] as unknown as LabProjectRef[]);
      const codingAgentRaw = (settingsData as RuntimeSettings | null)?.coding_agent || null;
      setRuntimeCodingAgent(codingAgentRaw);
      if (bc) {
        setInstruction(bc.instruction || '');
        setProjectId(bc.project_id || null);
        setCodingAgent(codingAgentRaw);
        setVersionAId(null);
        setVersionBId(null);
        await loadVersions(bc);
      }
      const runExistsInCase = sortedRuns.some((run) => run.id === selectedRunId);
      if (!runExistsInCase) {
        const firstId = sortedRuns.length > 0 ? sortedRuns[0]?.id || null : null;
        setSelectedRunId(firstId);
      }
    } catch (err) {
      message.errorFrom(err as Error, t('benchmark.toastDataLoadFailed'));
    } finally {
      setLoading(false);
    }
  }, [caseId, selectedRunId, loadVersions, t]);

  useEffect(() => {
    setSelectedRunId(null);
    setSelectedRun(null);
    setFileComparison([]);
    setSkillContentA(null);
    setSkillContentB(null);
    setArtifactMetaA(null);
    setArtifactMetaB(null);
    setDirtyA(false);
    setDirtyB(false);
    setResourceVersionA(0);
    setResourceVersionB(0);
    setResultsSelectedFilePath(null);
    setResultsFileFilter('different');
    setRunVersionSelections({});
    void load();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [caseId]);

  const loadRun = useCallback(async (runId: string | null) => {
    if (!runId) return;
    try {
      const run = await getRun(runId);
      setSelectedRun(run);
      const status = String(run.status || '').toUpperCase();
      if (status === 'WAITING_COMPARISON' || status === 'COMPLETED') {
        try {
          const fc = await fetchFileComparison(runId);
          setFileComparison(fc.files);
        } catch {
          setFileComparison([]);
        }
      } else {
        setFileComparison([]);
      }
      setResultsSelectedFilePath(null);
    } catch (err) {
      message.errorFrom(err as Error, t('benchmark.toastRunLoadFailed'));
    }
  }, [t]);

  useEffect(() => {
    if (selectedRunId) void loadRun(selectedRunId);
  }, [selectedRunId, loadRun]);

  useEffect(() => {
    setGraphArm('A');
  }, [selectedRunId]);

  useEffect(() => {
    if (graphArm === 'B' && !selectedRun?.run_b_id) {
      setGraphArm('A');
    }
  }, [graphArm, selectedRun?.run_b_id]);

  // Poll running run every 5s. selectedRun не в deps намеренно: он полностью
  // определяется selectedRunId + бэковым статусом; добавление его в массив приводило бы
  // к пересозданию таймера на каждый poll-ответ.
  useEffect(() => {
    if (!selectedRunId || !selectedRun) return undefined;
    if (String(selectedRun.status || '').toUpperCase() !== 'RUNNING') return undefined;
    const timer = setInterval(() => {
      void loadRun(selectedRunId);
    }, 5000);
    return () => clearInterval(timer);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [selectedRunId, selectedRun?.status, loadRun]);

  useEffect(() => {
    runStatusRef.current = String(selectedRun?.status || '').toUpperCase();
  }, [selectedRun?.id, selectedRun?.status]);

  useEffect(() => {
    selectedFilePathRef.current = resultsSelectedFilePath || null;
  }, [resultsSelectedFilePath]);

  const loadArtifactContent = useCallback(async (args: LoadArtifactArgs) => {
    const { type, id, versionId, versions, setContent, setMeta, setResourceVersion, setDirty } = args;
    if (!type || !id || type !== 'SKILL') {
      setContent(null);
      setMeta(null);
      setResourceVersion(0);
      setDirty(false);
      return;
    }
    const selectedVersion = resolveVersionLabelById(versions, versionId);
    try {
      const data = await fetchSkillContent(id, selectedVersion);
      setContent(data?.skill_markdown || data?.description || '');
      setMeta((data as LabArtifactMeta) || null);
      setResourceVersion(Number(data?.resource_version ?? 0));
      setDirty(false);
    } catch {
      setContent(null);
      setMeta(null);
      setResourceVersion(0);
      setDirty(false);
    }
  }, []);

  // Reload A/B content on case/version change.
  useEffect(() => {
    if (!benchCase) return;
    void loadArtifactContent({
      type: benchCase.artifact_type,
      id: benchCase.artifact_id,
      versionId: versionAId,
      versions: versionsA,
      setContent: setSkillContentA,
      setMeta: setArtifactMetaA,
      setResourceVersion: setResourceVersionA,
      setDirty: setDirtyA,
    });
    void loadArtifactContent({
      type: benchCase.artifact_type,
      id: benchCase.artifact_id_b,
      versionId: versionBId,
      versions: versionsB,
      setContent: setSkillContentB,
      setMeta: setArtifactMetaB,
      setResourceVersion: setResourceVersionB,
      setDirty: setDirtyB,
    });
  }, [benchCase, versionAId, versionBId, versionsA, versionsB, loadArtifactContent]);

  // Restore per-run version selections.
  useEffect(() => {
    if (!selectedRunId) return;
    const byRun = runVersionSelections[selectedRunId];
    const nextA = byRun?.a ?? selectedRun?.artifact_version_id ?? null;
    const nextB = byRun?.b ?? selectedRun?.artifact_version_id_b ?? null;
    setVersionAId(nextA);
    setVersionBId(nextB);
  }, [
    selectedRunId,
    selectedRun?.artifact_version_id,
    selectedRun?.artifact_version_id_b,
    runVersionSelections,
  ]);

  // ───────── Fullscreen ─────────

  useEffect(() => {
    const onFullscreenChange = () => {
      setIsWorkbenchFullscreen(document.fullscreenElement === workbenchPanelRef.current);
      setPortalContainer(resolvePortalContainer());
    };
    document.addEventListener('fullscreenchange', onFullscreenChange);
    onFullscreenChange();
    return () => {
      document.removeEventListener('fullscreenchange', onFullscreenChange);
    };
  }, []);

  const toggleFullscreen = useCallback(async (): Promise<void> => {
    try {
      const ref = workbenchPanelRef.current;
      if (!ref) return;
      if (document.fullscreenElement === ref) {
        await document.exitFullscreen();
        return;
      }
      if (!document.fullscreenElement) {
        await ref.requestFullscreen();
      }
    } catch {
      // ignore fullscreen API failures
    }
  }, []);

  return {
    caseId,
    monacoTheme,
    benchCase,
    setBenchCase,
    runs,
    setRuns,
    projects,
    runtimeCodingAgent,
    loading,
    selectedRunId,
    setSelectedRunId,
    selectedRun,
    setSelectedRun,
    fileComparison,
    setFileComparison,
    versionsA,
    setVersionsA,
    versionsB,
    setVersionsB,
    skillContentA,
    setSkillContentA,
    skillContentB,
    setSkillContentB,
    artifactMetaA,
    setArtifactMetaA,
    artifactMetaB,
    setArtifactMetaB,
    resourceVersionA,
    setResourceVersionA,
    resourceVersionB,
    setResourceVersionB,
    dirtyA,
    setDirtyA,
    dirtyB,
    setDirtyB,
    savingDraftA,
    setSavingDraftA,
    savingDraftB,
    setSavingDraftB,
    instruction,
    setInstruction,
    versionAId,
    setVersionAId,
    versionBId,
    setVersionBId,
    projectId,
    setProjectId,
    codingAgent,
    setCodingAgent,
    runVersionSelections,
    setRunVersionSelections,
    centerTab,
    setCenterTab,
    graphArm,
    setGraphArm,
    visiblePanels,
    setVisiblePanels,
    configDialogOpen,
    setConfigDialogOpen,
    resultsSelectedFilePath,
    setResultsSelectedFilePath,
    resultsFileFilter,
    setResultsFileFilter,
    isWorkbenchFullscreen,
    portalContainer,
    workbenchPanelRef,
    toggleFullscreen,
    editorRefs,
    monacoRefs,
    decorationIdsRef,
    selectedFilePathRef,
    runStatusRef,
    loadVersions,
    loadArtifactContent,
    loadRun,
  };
}

export type UseBenchmarkLabStateResult = ReturnType<typeof useBenchmarkLabState>;
