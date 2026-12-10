/**
 * useScheduleList — список расписаний + CRUD actions + filters/stats.
 *
 * Срез из god-хука useSchedule: загрузка projects/flows/schedules/settings,
 * derived rows/stats по фильтрам (search/status/project), CRUD-действия
 * (pause/resume/trigger/delete) + submit create/update.
 *
 * Машиная граница ui→api: хук ходит только через api/schedulesApi.
 */

import { useCallback, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ApiRequestError, idempotencyHeader, message, isFormValidationError } from '@shared/index';
import type { FormInstance } from 'antd';
import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { usePermissionVisibility } from '@shared/rbac/PermissionVisibility';
import {
  buildRepositoryLaunchPayload,
  normalizeCodingAgent,
  filterScheduleFlowsByRuntimeAgent,
  type PipelineProject,
  type PipelineFlow,
} from '@domains/project/pipeline';
import {
  extractFlowRepositoryAliases,
  buildRepositoryMappingState,
} from '@domains/runtime/lib';
import {
  fetchProjects,
  fetchFlows,
  fetchRuntimeSettings,
  fetchScheduleGatePreflight,
  listSchedules,
  createSchedule,
  updateSchedule,
  pauseSchedule,
  resumeSchedule,
  triggerSchedule,
  deleteSchedule,
} from '../api';
import type {
  ScheduleRecord,
  SchedulePayload,
  NamedOption,
  RepositoryAliasMapping,
  RepositoryBranchOverrides,
} from '../model';
import {
  EDITING_FLOW_SENTINEL,
  normalizeSearch,
  toRequestRowStatus,
} from './scheduleConstants';

export interface ScheduleStats {
  total: number;
  active: number;
  paused: number;
  failedLastRun: number;
  queuePending: number;
}

export interface UseScheduleListArgs {
  formReady: boolean;
  form: FormInstance;
  flowById: Map<string, PipelineFlow>;
  flowIdByCanonicalName: Map<string, string>;
  projectById: Map<string, PipelineProject>;
  selectedProjectId: string | null;
  editingSchedule: ScheduleRecord | null;
  selectedFlowId: string | null;
  flowDetails: PipelineFlow | null;
  repositoryAliasMapping: RepositoryAliasMapping;
  selectedFlowIsMultirepository: boolean;
  closeDialog: () => void;
  openEditDialog: (row: ScheduleRecord) => void;
  applyInitialProjectFields: (firstProject: PipelineProject | null) => void;
}

export interface UseScheduleListResult {
  // data
  projects: PipelineProject[];
  flows: PipelineFlow[];
  schedules: ScheduleRecord[];
  loading: boolean;
  dataReady: boolean;
  submitting: boolean;
  allowParallelRuns: boolean | null;
  setProjects: (value: PipelineProject[]) => void;
  setFlows: (value: PipelineFlow[]) => void;
  setSchedules: (value: ScheduleRecord[]) => void;
  // filters
  searchText: string;
  statusFilter: string | null;
  projectFilter: string | null;
  setSearchText: (value: string) => void;
  setStatusFilter: (value: string | null) => void;
  setProjectFilter: (value: string | null) => void;
  // derived options
  projectOptions: NamedOption[];
  rows: ScheduleRecord[];
  stats: ScheduleStats;
  // actions
  loadData: () => Promise<void>;
  submitSchedule: () => Promise<void>;
  runAction: (action: string, row: ScheduleRecord) => Promise<void>;
  toRequestRowStatus: (status: string | undefined) => string;
}

export function useScheduleList(args: UseScheduleListArgs): UseScheduleListResult {
  const { t } = useTranslation();
  const visible = usePermissionVisibility();
  const permissionVisible = useRef(visible);
  permissionVisible.current = visible;
  const modal = usePermissionModal();
  const triggerRequests = useRef(new Map<string, { key: string; sending: boolean }>());
  const {
    form,
    flowById,
    projectById,
    selectedProjectId,
    editingSchedule,
    selectedFlowId,
    flowDetails,
    repositoryAliasMapping,
    selectedFlowIsMultirepository,
    closeDialog,
    openEditDialog,
    applyInitialProjectFields,
  } = args;

  const [projects, setProjects] = useState<PipelineProject[]>([]);
  const [flows, setFlows] = useState<PipelineFlow[]>([]);
  const [schedules, setSchedules] = useState<ScheduleRecord[]>([]);
  const [loading, setLoading] = useState(false);
  const [dataReady, setDataReady] = useState(false);
  const readiness = useRef(false);
  readiness.current = args.formReady && dataReady && !loading;
  const [submitting, setSubmitting] = useState(false);
  const [allowParallelRuns, setAllowParallelRuns] = useState<boolean | null>(null);
  const [statusFilter, setStatusFilter] = useState<string | null>(null);
  const [projectFilter, setProjectFilter] = useState<string | null>(null);
  const [searchText, setSearchText] = useState('');

  const projectOptions = useMemo<NamedOption[]>(
    () => projects.map((project) => ({ value: project.id, label: project.name || project.id })),
    [projects],
  );

  // ───────── loadData ─────────
  const loadData = useCallback(async () => {
    setLoading(true);
    setDataReady(false);
    try {
      const [projectData, flowData, scheduleData, settingsData] = await Promise.all([
        fetchProjects(),
        fetchFlows(),
        listSchedules(),
        fetchRuntimeSettings(),
      ]);
      const activeProjects = (projectData || []).filter(
        (project) => String(project?.status || '').toLowerCase() === 'active',
      );
      const normalizedRuntimeAgent = normalizeCodingAgent(
        (settingsData as { coding_agent?: unknown } | null)?.coding_agent,
      );
      const publishedFlows = filterScheduleFlowsByRuntimeAgent(
        flowData || [],
        normalizedRuntimeAgent,
      );
      // let form set defaults if no project was selected yet
      applyInitialProjectFields(activeProjects[0] || null);
      setProjects(activeProjects);
      setFlows(publishedFlows);
      setSchedules(scheduleData || []);
      setDataReady(settingsData != null);
      setAllowParallelRuns(settingsData == null ? null
        : Boolean((settingsData as { allow_parallel_runs?: boolean }).allow_parallel_runs));
    } catch (err) {
      message.errorFrom(err, t('schedule.errorLoadSchedules'));
    } finally {
      setLoading(false);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [selectedProjectId, t]);

  // ───────── derived rows + stats ─────────
  const rows = useMemo(() => {
    const query = normalizeSearch(searchText);
    return (schedules || []).filter((row) => {
      if (statusFilter && row.status !== statusFilter) return false;
      if (projectFilter && row.project_id !== projectFilter) return false;
      if (!query) return true;
      const haystack = [
        projectById.get(row.project_id)?.name || '',
        row.flow_canonical_name,
        row.status,
        row.overlap_strategy,
        row.gate_mode,
        ...(Array.isArray(row.repository_aliases) ? row.repository_aliases : []),
        row.cron_expr,
        row.last_run_status,
      ]
        .join(' ')
        .toLowerCase();
      return haystack.includes(query);
    });
  }, [projectById, projectFilter, schedules, searchText, statusFilter]);

  const stats = useMemo<ScheduleStats>(() => {
    const byStatus = rows.reduce<Record<string, number>>((acc, row) => {
      const key = row.status || 'unknown';
      acc[key] = (acc[key] || 0) + 1;
      return acc;
    }, {});
    return {
      total: rows.length,
      active: byStatus.active || 0,
      paused: byStatus.paused || 0,
      failedLastRun: rows.filter((row) => row.last_launch_error_code || String(row.last_run_status || '').includes('fail'))
        .length,
      queuePending: rows.filter((row) => Boolean(row.queue_one_pending)).length,
    };
  }, [rows]);

  // ───────── submitSchedule ─────────
  const submitSchedule = async (): Promise<void> => {
    if (!readiness.current) return;
    const selection = { project: form.getFieldValue('project_id'), flow: form.getFieldValue('flow_id') };
    const stillReady = () => readiness.current && selection.project === form.getFieldValue('project_id')
      && selection.flow === form.getFieldValue('flow_id');
    try {
      const values = (await form.validateFields()) as SchedulePayload & {
        repository_branch_overrides?: RepositoryBranchOverrides;
      };
      if (!stillReady()) return;
      values.env = form.getFieldValue('env') || {};
      const flowCanonicalName =
        selectedFlowId === EDITING_FLOW_SENTINEL
          ? editingSchedule?.flow_canonical_name
          : selectedFlowId
            ? flowById.get(selectedFlowId)?.canonical_name
            : editingSchedule?.flow_canonical_name;
      if (!flowCanonicalName) {
        message.error(t('schedule.errorFlowNoCanonicalName'));
        return;
      }
      if (!values.project_id) {
        message.error(t('schedule.validationSelectProject'));
        return;
      }
      const gateNodes = await fetchScheduleGatePreflight(values.project_id, flowCanonicalName);
      if (!stillReady()) return;
      const bindings: Record<string, string> = {};
      const preserved = editingSchedule?.project_id === values.project_id
        && editingSchedule.flow_canonical_name === flowCanonicalName
        ? editingSchedule.external_gate_bindings || {} : {};
      for (const node of gateNodes) {
        const chosen = values.external_gate_bindings?.[node.node_id];
        if (node.status === 'missing') {
          message.error(t('schedule.externalGatesMissing', { nodeId: node.node_id, adapterType: node.adapter_type }));
          return;
        }
        if (chosen && node.active_adapters.some(adapter => adapter.id === chosen)) {
          bindings[node.node_id] = chosen;
        } else if (!preserved[node.node_id] && node.active_adapters.length === 1) {
          bindings[node.node_id] = node.active_adapters[0]!.id;
        } else {
          message.error(preserved[node.node_id]
            && !node.active_adapters.some(adapter => adapter.id === preserved[node.node_id])
            ? t('schedule.externalGatesStalePinned', { adapterId: preserved[node.node_id] })
            : t('schedule.externalGatesChooseForNode', { nodeId: node.node_id }));
          return;
        }
      }
      if (selectedFlowIsMultirepository) {
        const mappingState = buildRepositoryMappingState({
          flowAliases: extractFlowRepositoryAliases(flowDetails),
          selectedAliases: values.repository_aliases || [],
          mapping: repositoryAliasMapping,
        });
        if (!mappingState.launchable) {
          message.error(t('schedule.errorMapAliasesBeforeCreate'));
          return;
        }
      }
      setSubmitting(true);
      const project = projectById.get(values.project_id || '');
      const payload: SchedulePayload = {
        ...values,
        flow_canonical_name: flowCanonicalName,
        external_gate_bindings: bindings,
        repository_alias_mapping: repositoryAliasMapping,
      };
      if (editingSchedule?.id) {
        await updateSchedule({
          id: editingSchedule.id,
          values: payload,
          flowDetails,
          project,
          repositoryAliasMapping,
        });
        message.success(t('schedule.scheduleUpdated'));
      } else {
        await createSchedule({
          values: payload,
          flowDetails,
          project,
          repositoryAliasMapping,
        });
        message.success(t('schedule.scheduleCreated'));
      }
      // buildRepositoryLaunchPayload is invoked inside api/createSchedule — keep import referenced.
      void buildRepositoryLaunchPayload;
      closeDialog();
      await loadData();
    } catch (err) {
      if (isFormValidationError(err)) return;
      message.errorFrom(err, t('schedule.errorCreateSchedule'));
    } finally {
      setSubmitting(false);
    }
  };

  // ───────── runAction ─────────
  const runAction = async (action: string, row: ScheduleRecord): Promise<void> => {
    if (!permissionVisible.current) return;
    try {
      if (action === 'edit') {
        openEditDialog(row);
        return;
      }
      if (action === 'pause') {
        await pauseSchedule(row.id);
        message.success(t('schedule.schedulePaused'));
      } else if (action === 'resume') {
        await resumeSchedule(row.id);
        message.success(t('schedule.scheduleResumed'));
      } else if (action === 'trigger') {
        const requests = triggerRequests.current;
        const request = requests.get(row.id) ?? { key: idempotencyHeader(), sending: false };
        if (request.sending) return;
        requests.set(row.id, request);
        request.sending = true;
        let result: ScheduleRecord;
        try {
          result = await triggerSchedule(row.id, request.key);
          requests.delete(row.id);
        } catch (error) {
          if (error instanceof ApiRequestError && error.status < 500 && ![408, 409, 429].includes(error.status)) {
            requests.delete(row.id);
          }
          throw error;
        } finally {
          request.sending = false;
        }
        if (result.last_launch_error_code || result.last_run_status === 'failed_to_create') {
          message.error(result.last_launch_error_message || result.last_launch_error_code || t('schedule.errorScheduleAction'));
        } else {
          message.success(t('schedule.runTriggered'));
        }
      } else if (action === 'delete') {
        const confirmed = await new Promise<boolean>((resolve) => {
          modal.confirm({
            title: t('schedule.deleteConfirmTitle'),
            content: t('schedule.deleteConfirmContent'),
            okText: t('common.delete'),
            okButtonProps: { danger: true },
            onOk: () => resolve(true), onCancel: () => resolve(false),
          });
        });
        if (!confirmed || !permissionVisible.current) return;
        await deleteSchedule(row.id);
        triggerRequests.current.delete(row.id);
        message.success(t('schedule.scheduleDeleted'));
        await loadData();
        return;
      }
      await loadData();
    } catch (err) {
      message.errorFrom(err, t('schedule.errorScheduleAction'));
    }
  };

  return {
    projects,
    flows,
    schedules,
    loading,
    dataReady,
    submitting,
    allowParallelRuns,
    setProjects,
    setFlows,
    setSchedules,
    searchText,
    statusFilter,
    projectFilter,
    setSearchText,
    setStatusFilter,
    setProjectFilter,
    projectOptions,
    rows,
    stats,
    loadData,
    submitSchedule,
    runAction,
    toRequestRowStatus,
  };
}
