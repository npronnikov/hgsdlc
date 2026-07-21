/**
 * useBenchmarkLab — композитор state-хука для BenchmarkLabPage. Тонкий: собирает 3 под-хука
 * (useBenchmarkLabState / useBenchmarkRuns / useBenchmarkVerdict) в единый контракт,
 * идентичный v1 frontend/src/pages/BenchmarkLab.jsx (1899L).
 *
 *   - state:   state-хук: кейс/runs/projects/settings/form/A-B content/loaders/fullscreen/refs
 *   - runs:    action-хук: start/rerun + saveDraft + applyVersionSelection
 *   - verdict: action/state-хук: submitVerdict + line-comments + context-menu + decorations
 *
 * Композитор держит ещё derived (diffFiles/filteredResultFiles/resultTreeData/resultFileByPath/
 * selectedResultFile/commentGroups/runIdBySide/canOpenReviewPanel/canEditReview/isResultsReady/
 * headerProjectName/runInfoInstruction), graph runtime (useRunPolling), hidePanel/showPanel,
 * побочные эффекты привязки filteredResultFiles→resultsSelectedFilePath + centerTab→isResultsReady.
 *
 * UI (Lab*Tab.tsx) — state-less: всё, что им нужно, приходит из этого хука. Контракт
 * useBenchmarkLab() сохранён 1:1: внешние потребители (BenchmarkLabPage) не меняются.
 *
 * Машиная граница: хук ВЫЗЫВАЕТ только api/benchmarkLabApi и @domains/flow-editor/debug
 * useRunPolling, НЕ делает apiRequest напрямую (R5). Тип результата выводится через
 * ReturnType (как в useGate), чтобы не дублировать огромный интерфейс.
 */

import { useCallback, useEffect, useMemo } from 'react';
import { useParams } from 'react-router-dom';
// useRunPolling v1-контракта (run/nodes/gates/isActive) перенесён в домен flow-editor/debug
// как специализированная реализация; @shared/useRunPolling — generic-заглушка без run-данных.
import { useRunPolling } from '@domains/flow-editor/debug';
import {
  type AnyRecord,
  type LabPanelKey,
  type LabResultFile,
  isFileDifferent,
  toTreeData,
} from '../model';
import { useBenchmarkLabState } from './useBenchmarkLabState';
import { useBenchmarkRuns } from './useBenchmarkRuns';
import { useBenchmarkVerdict } from './useBenchmarkVerdict';

export function useBenchmarkLab() {
  const { caseId } = useParams<{ caseId: string }>();

  const state = useBenchmarkLabState(caseId);
  // Деструктурируем сеттеры/селекторы, чтобы useEffect/useMemo/useCallback видели стабильные
  // ссылки в deps и не тащили весь объект state в exhaustive-deps.
  const {
    setVisiblePanels,
    setResultsSelectedFilePath,
    setCenterTab,
  } = state;

  // ───────── Derived graph runtime (for LiveGraph) ─────────

  const selectedRuntimeRunId = useMemo(() => {
    if (!state.selectedRun) return null;
    if (state.graphArm === 'B' && state.selectedRun.run_b_id) return state.selectedRun.run_b_id;
    return state.selectedRun.run_a_id || state.selectedRun.run_b_id || null;
  }, [state.selectedRun, state.graphArm]);

  // useRunPolling из @domains/flow-editor/debug (1:1 контракт v1: возвращает
  // run/nodeExecutions/gates/isActive).
  const { run: graphRuntimeRunAny, nodeExecutions: graphNodeExecutionsAny, isActive: graphRunIsActiveAny } =
    useRunPolling(selectedRuntimeRunId);
  const graphRuntimeRun = (graphRuntimeRunAny || null) as AnyRecord | null;
  const graphNodeExecutions = (graphNodeExecutionsAny || []) as unknown as AnyRecord[];
  const graphRunIsActive = Boolean(graphRunIsActiveAny);

  // ───────── Derived (header/info) ─────────

  const headerProjectId =
    (graphRuntimeRun?.project_id as string | null | undefined) ||
    state.benchCase?.project_id ||
    state.projectId;
  const headerProjectName = useMemo(() => {
    if (!headerProjectId) return null;
    return state.projects.find((p) => p.id === headerProjectId)?.name || (headerProjectId as string);
  }, [state.projects, headerProjectId]);

  const runInfoInstruction = useMemo(() => {
    const runtimeInstruction = String(graphRuntimeRun?.feature_request || '').trim();
    if (runtimeInstruction) return runtimeInstruction;
    const caseInstruction = String(state.benchCase?.instruction || '').trim();
    if (caseInstruction) return caseInstruction;
    if (state.instruction) return state.instruction;
    return '—';
  }, [graphRuntimeRun?.feature_request, state.benchCase?.instruction, state.instruction]);

  // ───────── Derived (results) ─────────

  const diffFiles = useMemo(
    () => state.fileComparison.filter((f) => isFileDifferent(f)),
    [state.fileComparison],
  );

  const runIdBySide = useMemo(
    () => ({
      A: state.selectedRun?.run_a_id ? String(state.selectedRun.run_a_id) : null,
      B: state.selectedRun?.run_b_id ? String(state.selectedRun.run_b_id) : null,
    }),
    [state.selectedRun?.run_a_id, state.selectedRun?.run_b_id],
  );

  const canOpenReviewPanel = Boolean(state.selectedRun)
    && ['WAITING_COMPARISON', 'COMPLETED'].includes(
      String(state.selectedRun?.status || '').toUpperCase(),
    );
  const canEditReview =
    String(state.selectedRun?.status || '').toUpperCase() === 'WAITING_COMPARISON';
  const isResultsReady = Boolean(state.selectedRun)
    && (String(state.selectedRun?.status || '').toUpperCase() === 'WAITING_COMPARISON'
      || String(state.selectedRun?.status || '').toUpperCase() === 'COMPLETED');

  const filesWithMeta = useMemo(
    () => state.fileComparison.map((file) => ({ ...file, __different: isFileDifferent(file) })),
    [state.fileComparison],
  );
  const filteredResultFiles = useMemo(() => {
    if (state.resultsFileFilter === 'all') return filesWithMeta;
    if (state.resultsFileFilter === 'same') return filesWithMeta.filter((item) => !item.__different);
    return filesWithMeta.filter((item) => item.__different);
  }, [filesWithMeta, state.resultsFileFilter]);
  const resultTreeData = useMemo(() => toTreeData(filteredResultFiles), [filteredResultFiles]);
  const resultFileByPath = useMemo(() => {
    const map = new Map<string, LabResultFile & { __different: boolean }>();
    filesWithMeta.forEach((item) => map.set(item.path, item));
    return map;
  }, [filesWithMeta]);
  const selectedResultFile = useMemo(
    () => resultFileByPath.get(state.resultsSelectedFilePath || '') || null,
    [resultFileByPath, state.resultsSelectedFilePath],
  );

  useEffect(() => {
    if (filteredResultFiles.length === 0) {
      setResultsSelectedFilePath(null);
      return;
    }
    const exists = filteredResultFiles.some(
      (item) => item.path === state.resultsSelectedFilePath,
    );
    if (!exists) {
      setResultsSelectedFilePath(filteredResultFiles[0]?.path || null);
    }
  }, [filteredResultFiles, state.resultsSelectedFilePath, setResultsSelectedFilePath]);

  useEffect(() => {
    if (state.centerTab === 'results' && !isResultsReady) {
      setCenterTab('graph');
    }
  }, [state.centerTab, isResultsReady, setCenterTab]);

  // ───────── Panels hide/show ─────────

  const hidePanel = useCallback(
    (panelKey: LabPanelKey): void => {
      setVisiblePanels((prev) => prev.filter((key) => key !== panelKey));
    },
    [setVisiblePanels],
  );
  const showPanel = useCallback(
    (panelKey: LabPanelKey): void => {
      setVisiblePanels((prev) => (prev.includes(panelKey) ? prev : [...prev, panelKey]));
    },
    [setVisiblePanels],
  );

  // ───────── Sub-hooks (runs + verdict) ─────────

  const runsHook = useBenchmarkRuns({
    caseId,
    benchCase: state.benchCase,
    setRuns: state.setRuns,
    setSelectedRunId: state.setSelectedRunId,
    instruction: state.instruction,
    projectId: state.projectId,
    codingAgent: state.codingAgent,
    runtimeCodingAgent: state.runtimeCodingAgent,
    versionAId: state.versionAId,
    setVersionAId: state.setVersionAId,
    versionBId: state.versionBId,
    setVersionBId: state.setVersionBId,
    versionsA: state.versionsA,
    versionsB: state.versionsB,
    dirtyA: state.dirtyA,
    dirtyB: state.dirtyB,
    setSavingDraftA: state.setSavingDraftA,
    setSavingDraftB: state.setSavingDraftB,
    setSkillContentA: state.setSkillContentA,
    setSkillContentB: state.setSkillContentB,
    setArtifactMetaA: state.setArtifactMetaA,
    setArtifactMetaB: state.setArtifactMetaB,
    setResourceVersionA: state.setResourceVersionA,
    setResourceVersionB: state.setResourceVersionB,
    setDirtyA: state.setDirtyA,
    setDirtyB: state.setDirtyB,
    setCenterTab: state.setCenterTab,
    selectedRunId: state.selectedRunId,
    selectedRun: state.selectedRun,
    setRunVersionSelections: state.setRunVersionSelections,
    loadVersions: state.loadVersions,
    loadArtifactContent: state.loadArtifactContent,
  });

  const verdict = useBenchmarkVerdict({
    selectedRun: state.selectedRun,
    setSelectedRun: state.setSelectedRun,
    setRuns: state.setRuns,
    setCenterTab: state.setCenterTab,
    setResultsSelectedFilePath: state.setResultsSelectedFilePath,
    resultsSelectedFilePath: state.resultsSelectedFilePath,
    selectedResultFile,
    editorRefs: state.editorRefs,
    monacoRefs: state.monacoRefs,
    decorationIdsRef: state.decorationIdsRef,
    selectedFilePathRef: state.selectedFilePathRef,
    runStatusRef: state.runStatusRef,
    runIdBySide,
    canEditReview,
  });

  return {
    // Базовое state (route/case/runs/projects/form/A-B/fullscreen/refs/loaders) — из useBenchmarkLabState
    ...state,
    // runs (start/rerun + saveDraft + applyVersionSelection) — из useBenchmarkRuns
    ...runsHook,
    // verdict (submitVerdict + line-comments + context-menu + editor handlers) — из useBenchmarkVerdict
    ...verdict,
    // panels hide/show — реализованы здесь в композиторе
    hidePanel,
    showPanel,
    // graph runtime (для Graph-таба)
    selectedRuntimeRunId,
    graphRuntimeRun,
    graphNodeExecutions,
    graphRunIsActive,
    // derived: results + review
    diffFiles,
    filteredResultFiles,
    resultTreeData,
    resultFileByPath,
    selectedResultFile,
    runIdBySide,
    canOpenReviewPanel,
    canEditReview,
    isResultsReady,
    headerProjectName,
    runInfoInstruction,
  };
}

export type UseBenchmarkLabResult = ReturnType<typeof useBenchmarkLab>;
