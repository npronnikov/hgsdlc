/**
 * Срез 2/3 useBenchmarkLab: «runs-действия» — start/rerun + saveDraft + applyVersionSelection.
 *
 *   - handleStartRun: POST /benchmark/runs (через api.startRun, idempotencyHeader)
 *   - handleRerun:    POST /benchmark/runs/:id/rerun (через api.rerunRun)
 *   - buildRunOverridesPayload: сборка overrides (instruction/project/codingAgent/version AB)
 *   - saveDraft: POST /skills/:id/save + обработка resource_version conflict
 *   - applyVersionSelection: подтвердить через Modal.confirm выбор версии для A/B
 *
 * Принимает «примитивы» от useBenchmarkLabState (benchCase/setRuns/setSelectedRunId/...),
 * берёт ровно то, что нужно для своих действий. Чисто action-слой: состояние хранит
 * useBenchmarkLabState; verdict/line-comments живут в useBenchmarkVerdict.
 *
 * Сетевые вызовы делегированы в api/benchmarkLabApi.ts (R5).
 */

import { useCallback, useState } from 'react';
import { Modal } from 'antd';
import { useTranslation } from 'react-i18next';
import { message, toRussianError } from '@shared/index';
import {
  type LabArtifactMeta,
  type LabBenchCase,
  type LabBenchRun,
  type LabSide,
  type LabSkillVersion,
  type StartLabRunPayload,
  type SaveSkillDraftPayload,
  resolveEffectiveVersionId,
  resolveVersionLabelById,
  computeEffectiveDraftResourceVersion,
} from '../model';
import {
  startRun as apiStartRun,
  rerunRun as apiRerunRun,
  saveSkillDraft as apiSaveSkillDraft,
} from '../api';
import { type SaveDraftArgs } from './types';

export interface UseBenchmarkRunsArgs {
  // route
  caseId: string | undefined;
  // case + lists
  benchCase: LabBenchCase | null;
  setRuns: React.Dispatch<React.SetStateAction<LabBenchRun[]>>;
  setSelectedRunId: (id: string | null) => void;
  // form state
  instruction: string;
  projectId: string | null;
  codingAgent: string | null;
  runtimeCodingAgent: string | null;
  versionAId: string | null;
  setVersionAId: React.Dispatch<React.SetStateAction<string | null>>;
  versionBId: string | null;
  setVersionBId: React.Dispatch<React.SetStateAction<string | null>>;
  versionsA: LabSkillVersion[];
  versionsB: LabSkillVersion[];
  // dirty + saving flags for draft side-switching
  dirtyA: boolean;
  dirtyB: boolean;
  setSavingDraftA: React.Dispatch<React.SetStateAction<boolean>>;
  setSavingDraftB: React.Dispatch<React.SetStateAction<boolean>>;
  setSkillContentA: (value: string | null) => void;
  setSkillContentB: (value: string | null) => void;
  setArtifactMetaA: React.Dispatch<React.SetStateAction<LabArtifactMeta | null>>;
  setArtifactMetaB: React.Dispatch<React.SetStateAction<LabArtifactMeta | null>>;
  setResourceVersionA: React.Dispatch<React.SetStateAction<number>>;
  setResourceVersionB: React.Dispatch<React.SetStateAction<number>>;
  setDirtyA: (value: boolean) => void;
  setDirtyB: (value: boolean) => void;
  // centerTab switcher — applyVersionSelection переходит в edit-a/edit-b
  setCenterTab: React.Dispatch<React.SetStateAction<'graph' | 'results' | 'edit-a' | 'edit-b'>>;
  // selection perm — applyVersionSelection хранит выбор версии per-run
  selectedRunId: string | null;
  selectedRun: LabBenchRun | null;
  setRunVersionSelections: React.Dispatch<
    React.SetStateAction<Record<string, { a: string | null; b: string | null }>>
  >;
  // loaders for draft reload after save
  loadVersions: (bc: LabBenchCase | null) => Promise<void>;
  loadArtifactContent: (args: {
    type: string | null | undefined;
    id: string | null | undefined;
    versionId: string | null;
    versions: LabSkillVersion[];
    setContent: (value: string | null) => void;
    setMeta: (value: LabArtifactMeta | null) => void;
    setResourceVersion: (value: number) => void;
    setDirty: (value: boolean) => void;
  }) => Promise<void>;
}

export interface UseBenchmarkRunsResult {
  starting: boolean;
  handleStartRun: () => Promise<boolean>;
  handleRerun: (sourceRun: LabBenchRun) => Promise<void>;
  saveDraft: (args: SaveDraftArgs) => Promise<void>;
  applyVersionSelection: (side: LabSide, nextVersionId: string | null, nextLabel: string) => void;
}

export function useBenchmarkRuns(args: UseBenchmarkRunsArgs): UseBenchmarkRunsResult {
  const { t } = useTranslation();
  const {
    caseId,
    benchCase,
    setRuns,
    setSelectedRunId,
    instruction,
    projectId,
    codingAgent,
    runtimeCodingAgent,
    versionAId,
    setVersionAId,
    versionBId,
    setVersionBId,
    versionsA,
    versionsB,
    dirtyA,
    dirtyB,
    setSavingDraftA,
    setSavingDraftB,
    setSkillContentA,
    setSkillContentB,
    setArtifactMetaA,
    setArtifactMetaB,
    setResourceVersionA,
    setResourceVersionB,
    setDirtyA,
    setDirtyB,
    setCenterTab,
    selectedRunId,
    selectedRun,
    setRunVersionSelections,
    loadVersions,
    loadArtifactContent,
  } = args;

  const [starting, setStarting] = useState(false);

  // ───────── Build payloads ─────────

  const buildRunOverridesPayload = useCallback(
    (): Pick<
      StartLabRunPayload,
      | 'instruction_override'
      | 'project_id_override'
      | 'coding_agent'
      | 'artifact_version_id_override'
      | 'artifact_version_id_b_override'
    > => ({
      instruction_override:
        instruction && instruction !== benchCase?.instruction ? instruction : null,
      project_id_override:
        projectId && projectId !== benchCase?.project_id ? projectId : null,
      coding_agent: codingAgent || runtimeCodingAgent || null,
      artifact_version_id_override: resolveEffectiveVersionId(versionAId, versionsA),
      artifact_version_id_b_override: resolveEffectiveVersionId(versionBId, versionsB),
    }),
    [
      instruction,
      benchCase?.instruction,
      projectId,
      benchCase?.project_id,
      codingAgent,
      runtimeCodingAgent,
      versionAId,
      versionBId,
      versionsA,
      versionsB,
    ],
  );

  // ───────── Actions ─────────

  const handleStartRun = useCallback(async (): Promise<boolean> => {
    if (!caseId || !benchCase) return false;
    setStarting(true);
    try {
      const run = await apiStartRun({ case_id: caseId, ...buildRunOverridesPayload() });
      message.success(t('benchmark.toastRunStartedShort'));
      setRuns((prev) => [run, ...prev]);
      setSelectedRunId(run.id);
      return true;
    } catch (err) {
      message.errorFrom(err as Error, t('benchmark.toastStartFailed'));
      return false;
    } finally {
      setStarting(false);
    }
  }, [caseId, benchCase, buildRunOverridesPayload, setRuns, setSelectedRunId, t]);

  const handleRerun = useCallback(
    async (sourceRun: LabBenchRun): Promise<void> => {
      setStarting(true);
      try {
        const run = await apiRerunRun(sourceRun.id, buildRunOverridesPayload());
        message.success(t('benchmark.toastRerunStarted'));
        setRuns((prev) => [run, ...prev]);
        setSelectedRunId(run.id);
      } catch (err) {
        message.errorFrom(err as Error, t('benchmark.toastRerunFailed'));
      } finally {
        setStarting(false);
      }
    },
    [buildRunOverridesPayload, setRuns, setSelectedRunId, t],
  );

  const saveDraft = useCallback(
    async (draftArgs: SaveDraftArgs): Promise<void> => {
      const { side, type, id, content, meta, versions, resourceVersion } = draftArgs;
      if (!type || !id || !meta) {
        message.error(t('benchmark.toastNoArtifact'));
        return;
      }
      const isA = side === 'A';
      const setSaving = isA ? setSavingDraftA : setSavingDraftB;
      const setContent = isA ? setSkillContentA : setSkillContentB;
      const setMeta = isA ? setArtifactMetaA : setArtifactMetaB;
      const setRv = isA ? setResourceVersionA : setResourceVersionB;
      const setDirty = isA ? setDirtyA : setDirtyB;
      const currentVersionId = isA ? versionAId : versionBId;

      const currentVersion = meta.version || resolveVersionLabelById(versions, currentVersionId);
      const effectiveResourceVersion = computeEffectiveDraftResourceVersion(
        versions,
        currentVersion || null,
        resourceVersion,
      );

      setSaving(true);
      try {
        const payload: SaveSkillDraftPayload = {
          name: meta.name,
          description: meta.description,
          skill_id: meta.skill_id || id,
          coding_agent: meta.coding_agent,
          team_code: meta.team_code,
          platform_code: meta.platform_code,
          tags: meta.tags || [],
          skill_kind: meta.skill_kind,
          scope: meta.scope,
          lifecycle_status: meta.lifecycle_status,
          forked_from: meta.forked_from || undefined,
          files: [{ path: 'SKILL.md', text_content: content || '', is_executable: false }],
          publish: false,
          release: false,
          base_version: currentVersion || undefined,
          resource_version: effectiveResourceVersion,
        };
        const response = await apiSaveSkillDraft(id, payload);
        setContent((response?.skill_markdown as string | undefined) || content || '');
        setMeta((response as LabArtifactMeta) || null);
        setRv(Number(response?.resource_version ?? effectiveResourceVersion));
        await loadVersions(benchCase);
        setDirty(false);
        message.success(t('benchmark.toastDraftSaved'));
      } catch (err) {
        const errText = String((err as Error)?.message || '');
        if (/resource_version mismatch for draft/i.test(errText)) {
          message.warning(t('benchmark.toastDraftConflict'));
          await loadArtifactContent({
            type,
            id,
            versionId: currentVersionId,
            versions,
            setContent,
            setMeta,
            setResourceVersion: setRv,
            setDirty,
          });
          return;
        }
        message.error(toRussianError((err as Error)?.message, t('benchmark.toastDraftSaveFailed')));
      } finally {
        setSaving(false);
      }
    },
    [
      versionAId,
      versionBId,
      benchCase,
      loadVersions,
      loadArtifactContent,
      setSavingDraftA,
      setSavingDraftB,
      setSkillContentA,
      setSkillContentB,
      setArtifactMetaA,
      setArtifactMetaB,
      setResourceVersionA,
      setResourceVersionB,
      setDirtyA,
      setDirtyB,
      t,
    ],
  );

  const applyVersionSelection = useCallback(
    (side: LabSide, nextVersionId: string | null, nextLabel: string): void => {
      const isA = side === 'A';
      const currentId = isA
        ? (resolveEffectiveVersionId(versionAId, versionsA) || '')
        : (resolveEffectiveVersionId(versionBId, versionsB) || '');
      if (currentId === (nextVersionId || '')) {
        return;
      }
      const isDirty = isA ? dirtyA : dirtyB;
      Modal.confirm({
        title: t('benchmark.applyVersionTitle', { side: isA ? 'A' : 'B', label: nextLabel }),
        content: isDirty
          ? t('benchmark.applyVersionDirty')
          : t('benchmark.applyVersionClean'),
        okText: t('benchmark.applyAction'),
        okButtonProps: { danger: isDirty },
        cancelText: t('common.cancel'),
        onOk: () => {
          if (isA) {
            setVersionAId(nextVersionId || null);
            setCenterTab('edit-a');
          } else {
            setVersionBId(nextVersionId || null);
            setCenterTab('edit-b');
          }
          if (selectedRunId) {
            setRunVersionSelections((prev) => {
              const previous = prev[selectedRunId];
              return {
                ...prev,
                [selectedRunId]: {
                  a: isA
                    ? (nextVersionId || null)
                    : (previous?.a ?? selectedRun?.artifact_version_id ?? null),
                  b: isA
                    ? (previous?.b ?? selectedRun?.artifact_version_id_b ?? null)
                    : (nextVersionId || null),
                },
              };
            });
          }
        },
      });
    },
    [
      dirtyA,
      dirtyB,
      versionAId,
      versionBId,
      selectedRunId,
      selectedRun?.artifact_version_id,
      selectedRun?.artifact_version_id_b,
      versionsA,
      versionsB,
      setVersionAId,
      setVersionBId,
      setCenterTab,
      setRunVersionSelections,
      t,
    ],
  );

  return {
    starting,
    handleStartRun,
    handleRerun,
    saveDraft,
    applyVersionSelection,
  };
}
