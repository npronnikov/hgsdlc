/**
 * useSchedule — композитор состояния страницы Schedule.
 *
 * Связывает два среза:
 *   - useScheduleForm — antd Form, выбранные project/flow, flow details, env-vars,
 *     repository mapping/branch overrides, publish mode, dialog state.
 *   - useScheduleList — projects/flows/schedules, фильтры (search/status/project),
 *     rows/stats, CRUD actions (pause/resume/trigger/delete), submit create/update.
 *
 * Контракт `useSchedule()` сохранён 1:1: UI-компоненты (SchedulePage + секции) не
 * должны ломаться. Машиная граница ui→api: оба среза ходят только через api/schedulesApi.
 *
 * Константы/хелперы вынесены в scheduleConstants, чтобы избежать циклических импортов
 * между композитором и под-хуками.
 *
 * Архитектура состояния:
 *   - projects/flows/schedules — живут в useScheduleList (он же их грузит).
 *   - selectedProjectId — живёт в композиторе (его знают и форма, и список).
 *   - projectById/flowById/flowIdByCanonicalName — derived maps композитора,
 *     вычисляются из list.projects/list.flows и пробрасываются в оба под-хука.
 *
 * Это даёт один источник правды для projects/flows и устраняет circular update
 * (композитор -> setState в под-хук -> композитор).
 */

import { useEffect, useMemo, useState } from 'react';
import type { FormInstance } from 'antd';
import type { toPublishModeSelectOptions } from '@shared/index';
import type {
  PipelineProject,
  PipelineFlow,
} from '@domains/project/pipeline';
import type { RepositoryMappingState } from '@domains/runtime/lib';
import type {
  ScheduleRecord,
  NamedOption,
  FlowOption,
  RepositoryAliasMapping,
} from '../model';
import { useScheduleForm } from './useScheduleForm';
import { useScheduleList } from './useScheduleList';
import { useScheduleExternalGateBindings } from './useScheduleExternalGateBindings';
import {
  EDITING_FLOW_SENTINEL,
  SCHEDULE_DEFAULT_TIMEZONE,
  scheduleStatusOptions,
  overlapLabels,
  gateModeLabels,
  statusColor,
  formatTimestamp,
  normalizeSearch,
  toRequestRowStatus,
} from './scheduleConstants';

// re-export public surface expected by consumers (hooks/index.ts → ../index.ts)
export {
  EDITING_FLOW_SENTINEL,
  SCHEDULE_DEFAULT_TIMEZONE,
  scheduleStatusOptions,
  overlapLabels,
  gateModeLabels,
  statusColor,
  formatTimestamp,
  normalizeSearch,
};

export interface UseScheduleResult {
  form: FormInstance;
  // data
  projects: PipelineProject[];
  flows: PipelineFlow[];
  schedules: ScheduleRecord[];
  loading: boolean;
  submitting: boolean;
  allowParallelRuns: boolean | null;
  // dialog state
  createOpen: boolean;
  editingSchedule: ScheduleRecord | null;
  // selectors
  selectedProjectId: string | null;
  selectedFlowId: string | null;
  flowDetails: PipelineFlow | null;
  flowDetailsLoading: boolean;
  flowDetailsError: string;
  retryFlowDetails: () => void;
  canSubmitSchedule: boolean;
  dataReady: boolean;
  gatePreflight: ReturnType<typeof useScheduleExternalGateBindings>;
  requiredEnvVars: string[];
  envFields?: import('@shared/lib/envVariables').EnvField[];
  branchOverridesOpen: boolean;
  repositoryMappingOpen: boolean;
  repositoryAliasMapping: RepositoryAliasMapping;
  publishModeSelectOptions: ReturnType<typeof toPublishModeSelectOptions>;
  publishModeValue: string | undefined;
  // filters
  searchText: string;
  statusFilter: string | null;
  projectFilter: string | null;
  // derived maps/options
  projectById: Map<string, PipelineProject>;
  projectOptions: NamedOption[];
  flowOptions: FlowOption[];
  rows: ScheduleRecord[];
  stats: {
    total: number;
    active: number;
    paused: number;
    failedLastRun: number;
    queuePending: number;
  };
  // repository derived (для формы)
  selectedProject: PipelineProject | null;
  selectedProjectRepositories: { alias: string; default_branch: string }[];
  selectedProjectRepositoryOptions: { value: string; label: string; tagLabel: string }[];
  selectedScheduleRepositories: { alias: string; default_branch: string }[];
  selectedProjectIsMultirepository: boolean;
  selectedProjectAliasOptionsForMapping: { value: string; label: string }[];
  selectedProjectAliasOptionsForArtifacts: { value: string; label: string }[];
  flowAliasOptionsForMapping: { value: string; label: string }[];
  flowAliasByProjectAlias: Record<string, string>;
  showProjectArtifactsRepositorySelect: boolean;
  selectedFlowIsMultirepository: boolean;
  selectedFlowIsSingleRepository: boolean;
  repositoryMappingState: RepositoryMappingState | null;
  repositoryAliasesValue: string[] | undefined;
  // setters / actions
  setSearchText: (value: string) => void;
  setStatusFilter: (value: string | null) => void;
  setProjectFilter: (value: string | null) => void;
  setBranchOverridesOpen: (updater: (value: boolean) => boolean) => void;
  setRepositoryMappingOpen: (updater: (value: boolean) => boolean) => void;
  setSelectedProjectId: (value: string | null) => void;
  setSelectedFlowId: (value: string | null) => void;
  handleRepositoryAliasesChange: (aliases: string[] | string) => void;
  handleFlowAliasMappingChange: (projectAlias: string, flowAlias: string) => void;
  openCreateDialog: () => void;
  openEditDialog: (row: ScheduleRecord) => void;
  closeDialog: () => void;
  submitSchedule: () => Promise<void>;
  loadData: () => Promise<void>;
  runAction: (action: string, row: ScheduleRecord) => Promise<void>;
  toRequestRowStatus: (status: string | undefined) => string;
}

export function useSchedule(): UseScheduleResult {
  // selectedProjectId — shared between form (dialog open / reset) and list (loadData deps).
  const [selectedProjectId, setSelectedProjectId] = useState<string | null>(null);

  // projects/flows/schedules live in list slice. But the form slice needs access to
  // projects/flows/projectById synchronously during initial render (before loadData resolves).
  // So we keep a synced mirror here that is fed from the list slice via a sync effect,
  // and pass it into the form slice. The form slice treats these as read-only inputs.
  const [projectsMirror, setProjectsMirror] = useState<PipelineProject[]>([]);
  const [flowsMirror, setFlowsMirror] = useState<PipelineFlow[]>([]);

  const projectById = useMemo(
    () => new Map(projectsMirror.map((project) => [project.id, project])),
    [projectsMirror],
  );
  const flowById = useMemo(
    () => new Map(flowsMirror.map((flow) => [flow.flow_id, flow])),
    [flowsMirror],
  );
  const flowIdByCanonicalName = useMemo(
    () => new Map(flowsMirror.map((flow) => [flow.canonical_name || '', flow.flow_id])),
    [flowsMirror],
  );

  const form = useScheduleForm({
    projects: projectsMirror,
    flows: flowsMirror,
    projectById,
    selectedProjectId,
    setSelectedProjectId,
  });

  const gatePreflight = useScheduleExternalGateBindings({ form: form.form, open: form.createOpen,
    flows: form.flowOptions, editingSchedule: form.editingSchedule });
  const list = useScheduleList({
    formReady: form.flowDetailsReady && gatePreflight.ready,
    form: form.form,
    flowById,
    flowIdByCanonicalName,
    projectById,
    selectedProjectId,
    editingSchedule: form.editingSchedule,
    selectedFlowId: form.selectedFlowId,
    flowDetails: form.flowDetails,
    repositoryAliasMapping: form.repositoryAliasMapping,
    selectedFlowIsMultirepository: form.selectedFlowIsMultirepository,
    closeDialog: form.closeDialog,
    openEditDialog: form.openEditDialog,
    applyInitialProjectFields: form.applyInitialProjectFields,
  });

  // sync projects/flows from list slice into composer mirror + form slice inputs
  useEffect(() => {
    setProjectsMirror(list.projects);
    setFlowsMirror(list.flows);
  }, [list.projects, list.flows]);

  // initial load on mount
  useEffect(() => {
    void list.loadData();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const selectedProject = useMemo<PipelineProject | null>(
    () => projectById.get(selectedProjectId || '') || null,
    [projectById, selectedProjectId],
  );

  return {
    form: form.form,
    projects: list.projects,
    flows: list.flows,
    schedules: list.schedules,
    loading: list.loading,
    submitting: list.submitting,
    allowParallelRuns: list.allowParallelRuns,
    createOpen: form.createOpen,
    editingSchedule: form.editingSchedule,
    selectedProjectId,
    selectedFlowId: form.selectedFlowId,
    flowDetails: form.flowDetails,
    flowDetailsLoading: form.flowDetailsLoading,
    flowDetailsError: form.flowDetailsError,
    retryFlowDetails: form.retryFlowDetails,
    canSubmitSchedule: list.dataReady && !list.loading && form.flowDetailsReady && gatePreflight.ready,
    dataReady: list.dataReady,
    gatePreflight,
    requiredEnvVars: form.requiredEnvVars,
    envFields: form.envFields,
    branchOverridesOpen: form.branchOverridesOpen,
    repositoryMappingOpen: form.repositoryMappingOpen,
    repositoryAliasMapping: form.repositoryAliasMapping,
    publishModeSelectOptions: form.publishModeSelectOptions,
    publishModeValue: form.publishModeValue,
    searchText: list.searchText,
    statusFilter: list.statusFilter,
    projectFilter: list.projectFilter,
    projectById,
    projectOptions: list.projectOptions,
    flowOptions: form.flowOptions,
    rows: list.rows,
    stats: list.stats,
    selectedProject,
    selectedProjectRepositories: form.selectedProjectRepositories,
    selectedProjectRepositoryOptions: form.selectedProjectRepositoryOptions,
    selectedScheduleRepositories: form.selectedScheduleRepositories,
    selectedProjectIsMultirepository: form.selectedProjectIsMultirepository,
    selectedProjectAliasOptionsForMapping: form.selectedProjectAliasOptionsForMapping,
    selectedProjectAliasOptionsForArtifacts: form.selectedProjectAliasOptionsForArtifacts,
    flowAliasOptionsForMapping: form.flowAliasOptionsForMapping,
    flowAliasByProjectAlias: form.flowAliasByProjectAlias,
    showProjectArtifactsRepositorySelect: form.showProjectArtifactsRepositorySelect,
    selectedFlowIsMultirepository: form.selectedFlowIsMultirepository,
    selectedFlowIsSingleRepository: form.selectedFlowIsSingleRepository,
    repositoryMappingState: form.repositoryMappingState,
    repositoryAliasesValue: form.repositoryAliasesValue,
    setSearchText: list.setSearchText,
    setStatusFilter: list.setStatusFilter,
    setProjectFilter: list.setProjectFilter,
    setBranchOverridesOpen: form.setBranchOverridesOpen,
    setRepositoryMappingOpen: form.setRepositoryMappingOpen,
    setSelectedProjectId: form.handleProjectChange,
    setSelectedFlowId: form.setSelectedFlowId,
    handleRepositoryAliasesChange: form.handleRepositoryAliasesChange,
    handleFlowAliasMappingChange: form.handleFlowAliasMappingChange,
    openCreateDialog: form.openCreateDialog,
    openEditDialog: form.openEditDialog,
    closeDialog: form.closeDialog,
    submitSchedule: list.submitSchedule,
    loadData: list.loadData,
    runAction: list.runAction,
    toRequestRowStatus,
  };
}
