/**
 * useScheduleForm — состояние формы Schedule (создание/редактирование).
 *
 * Срез из god-хука useSchedule: хранит antd Form, выбранные project/flow,
 * загружает flow details, выводит env-vars, repository mapping/branch overrides
 * и publish mode. Хук ходит только через api/schedulesApi.
 *
 * Контракт: возвращает данные/сеттеры формы, но НЕ CRUD списка — это useScheduleList.
 */

import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Form } from 'antd';
import {
  message,
  getFirstEnabledPublishMode,
  usePublishModes,
  toPublishModeSelectOptions,
} from '@shared/index';
import {
  isMultirepositoryFlow,
  projectRepositories,
  type PipelineProject,
  type PipelineFlow,
} from '@domains/project/pipeline';
import {
  buildRepositoryAliasMapping,
  buildRepositoryMappingState,
  extractFlowRepositoryAliases,
  type RepositoryMappingState,
} from '@domains/runtime/lib';
import { collectRequiredEnvVarsFromNodes, type EnvField } from '@shared/lib/envVariables';
import { parse as parseYaml } from 'yaml';
import { fetchFlowDetails } from '../api';
import type {
  ScheduleRecord,
  FlowOption,
  RepositoryAliasMapping,
} from '../model';
import {
  EDITING_FLOW_SENTINEL,
  SCHEDULE_DEFAULT_TIMEZONE,
  defaultBranchForProject,
  defaultRepositoryAliasesForFlow,
  parseEnvJson,
} from './scheduleConstants';
import type {
  UseScheduleFormArgs,
  UseScheduleFormResult,
} from './useScheduleForm.types';

const DEFAULT_TIMEZONE = SCHEDULE_DEFAULT_TIMEZONE;

export function useScheduleForm(args: UseScheduleFormArgs): UseScheduleFormResult {
  const { t } = useTranslation();
  const { projects, flows, projectById, selectedProjectId, setSelectedProjectId } = args;
  const [form] = Form.useForm();
  const [createOpen, setCreateOpen] = useState(false);
  const [editingSchedule, setEditingSchedule] = useState<ScheduleRecord | null>(null);
  const [selectedFlowId, setSelectedFlowId] = useState<string | null>(null);
  const [flowDetails, setFlowDetails] = useState<PipelineFlow | null>(null);
  const [branchOverridesOpen, setBranchOverridesOpen] = useState(false);
  const [repositoryMappingOpen, setRepositoryMappingOpen] = useState(false);
  const [repositoryAliasMapping, setRepositoryAliasMapping] = useState<RepositoryAliasMapping>({});
  const [requiredEnvVars, setRequiredEnvVars] = useState<string[]>([]);
  const [envFields, setEnvFields] = useState<EnvField[]>();
  const [flowDetailsLoading, setFlowDetailsLoading] = useState(false);

  const publishModeOptions = usePublishModes('schedule', selectedProjectId);
  const publishModeValue = Form.useWatch('publish_mode', form) as string | undefined;
  const repositoryAliasesValue = Form.useWatch('repository_aliases', form) as
    | string[]
    | undefined;
  const publishModeSelectOptions = useMemo(
    () => toPublishModeSelectOptions(publishModeOptions),
    [publishModeOptions],
  );

  const flowIdByCanonicalName = useMemo(
    () => new Map((flows || []).map((flow) => [flow.canonical_name || '', flow.flow_id])),
    [flows],
  );

  const flowOptions = useMemo<FlowOption[]>(() => {
    const options: FlowOption[] = flows.map((flow) => ({
      value: flow.flow_id,
      label: flow.canonical_name || flow.flow_id,
      canonicalName: flow.canonical_name || '',
    }));
    if (
      editingSchedule?.flow_canonical_name &&
      !flowIdByCanonicalName.has(editingSchedule.flow_canonical_name)
    ) {
      options.unshift({
        value: EDITING_FLOW_SENTINEL,
        label: t('schedule.currentFlowOption', { name: editingSchedule.flow_canonical_name }),
        canonicalName: editingSchedule.flow_canonical_name,
      });
    }
    return options;
  }, [editingSchedule, flowIdByCanonicalName, flows, t]);

  const selectedProject = useMemo<PipelineProject | null>(
    () => projectById.get(selectedProjectId || '') || null,
    [projectById, selectedProjectId],
  );
  const selectedProjectRepositories = useMemo(
    () => projectRepositories(selectedProject),
    [selectedProject],
  );
  const selectedProjectIsMultirepository = selectedProjectRepositories.length > 1;
  const selectedProjectRepositoryOptions = useMemo(() => {
    return selectedProjectRepositories.map((repository) => {
      const defaultBranch = repository?.default_branch || 'main';
      return {
        value: repository.alias,
        label: repository.alias,
        tagLabel: `repo:${repository.alias}->branch(${defaultBranch})`,
      };
    });
  }, [selectedProjectRepositories]);

  const selectedRepositoryAliasList = useMemo(
    () =>
      (Array.isArray(repositoryAliasesValue) ? repositoryAliasesValue : [])
        .map((alias) => String(alias || '').trim())
        .filter(Boolean),
    [repositoryAliasesValue],
  );

  const selectedScheduleRepositories = useMemo(
    () =>
      selectedProjectRepositories.filter((repository) =>
        selectedRepositoryAliasList.includes(repository.alias),
      ),
    [selectedProjectRepositories, selectedRepositoryAliasList],
  );

  const selectedFlowIsMultirepository = isMultirepositoryFlow(flowDetails);
  const selectedFlowIsSingleRepository = Boolean(
    selectedFlowId && selectedFlowId !== EDITING_FLOW_SENTINEL && flowDetails && !selectedFlowIsMultirepository,
  );

  const selectedProjectAliasOptionsForMapping = useMemo(
    () => selectedScheduleRepositories.map((r) => ({ value: r.alias, label: r.alias })),
    [selectedScheduleRepositories],
  );
  const selectedProjectAliasOptionsForArtifacts = selectedProjectAliasOptionsForMapping;

  const repositoryMappingState = useMemo<RepositoryMappingState | null>(() => {
    if (!selectedFlowIsMultirepository) return null;
    return buildRepositoryMappingState({
      flowAliases: extractFlowRepositoryAliases(flowDetails),
      selectedAliases: selectedRepositoryAliasList,
      mapping: repositoryAliasMapping,
    });
  }, [
    flowDetails,
    repositoryAliasMapping,
    selectedFlowIsMultirepository,
    selectedRepositoryAliasList,
  ]);

  const flowAliasByProjectAlias = useMemo(() => {
    const entries = Object.entries(repositoryMappingState?.effectiveMapping || {});
    return Object.fromEntries(entries.map(([flowAlias, projectAlias]) => [projectAlias, flowAlias]));
  }, [repositoryMappingState?.effectiveMapping]);

  const flowAliasOptionsForMapping = useMemo(
    () => (repositoryMappingState?.flowAliases || []).map((alias) => ({ value: alias, label: alias })),
    [repositoryMappingState?.flowAliases],
  );

  const showProjectArtifactsRepositorySelect =
    selectedFlowIsSingleRepository && selectedRepositoryAliasList.length > 1;

  // ───────── reset repository_aliases при смене project (только вне редактирования) ─────────
  useEffect(() => {
    if (!selectedProjectId || editingSchedule) return;
    const project = projectById.get(selectedProjectId);
    if (project) {
      form.setFieldValue('target_branch', defaultBranchForProject(project));
      const defaultAliases = defaultRepositoryAliasesForFlow(project);
      form.setFieldValue('repository_aliases', defaultAliases);
      form.setFieldValue('flow_repository_alias', defaultAliases[0]);
      form.setFieldValue('repository_branch_overrides', {});
    }
  }, [selectedProjectId, projectById, form, editingSchedule]);

  // ───────── пересборка alias mapping при смене project или flow ─────────
  useEffect(() => {
    if (!selectedProjectId || editingSchedule) return;
    const project = projectById.get(selectedProjectId);
    if (project) {
      setRepositoryAliasMapping(
        buildRepositoryAliasMapping({
          flowAliases: extractFlowRepositoryAliases(flowDetails),
          selectedAliases: defaultRepositoryAliasesForFlow(project),
        }) || {},
      );
    }
  }, [selectedProjectId, projectById, flowDetails, form, editingSchedule]);

  // ───────── publish_mode по умолчанию (вне редактирования) ─────────
  useEffect(() => {
    if (editingSchedule) return;
    const selectedMode = (publishModeOptions || []).find((item) => item.value === publishModeValue);
    const nextPublishMode = getFirstEnabledPublishMode(publishModeOptions);
    if ((!publishModeValue || !selectedMode || selectedMode.enabled === false) && nextPublishMode) {
      form.setFieldValue('publish_mode', nextPublishMode);
    }
  }, [editingSchedule, form, publishModeOptions, publishModeValue]);

  // ───────── flow details loading ─────────
  useEffect(() => {
    if (!selectedFlowId) {
      setFlowDetails(null);
      setRepositoryMappingOpen(false);
      setRepositoryAliasMapping({});
      setRequiredEnvVars([]);
      setEnvFields(undefined);
      form.setFieldValue('env', {});
      form.setFieldValue('repository_aliases', []);
      form.setFieldValue('flow_repository_alias', undefined);
      return;
    }
    if (selectedFlowId === EDITING_FLOW_SENTINEL) {
      setFlowDetails(null);
      setRequiredEnvVars([]);
      setEnvFields(undefined);
      return;
    }
    let active = true;
    const loadFlowDetailsEffect = async () => {
      setFlowDetailsLoading(true);
      try {
        const details = await fetchFlowDetails(selectedFlowId);
        if (!active) return;
        setFlowDetails(details);
        const parsed = parseYaml(details?.flow_yaml || '') as
          | { nodes?: Record<string, unknown>[]; env_fields?: EnvField[] }
          | null;
        const rawNodes = Array.isArray(parsed?.nodes) ? parsed.nodes : [];
        const keys = collectRequiredEnvVarsFromNodes(rawNodes);
        setRequiredEnvVars(keys);
        setEnvFields(parsed?.env_fields);
        const project = projectById.get(form.getFieldValue('project_id') || '');
        const defaultAliases = defaultRepositoryAliasesForFlow(project);
        form.setFieldValue('repository_aliases', defaultAliases);
        form.setFieldValue('flow_repository_alias', defaultAliases[0]);
        setRepositoryAliasMapping(
          buildRepositoryAliasMapping({
            flowAliases: extractFlowRepositoryAliases(details),
            selectedAliases: defaultAliases,
          }) || {},
        );
        const currentEnv = (form.getFieldValue('env') || {}) as Record<string, string>;
        const nextEnv: Record<string, string> = {};
        keys.forEach((key) => {
          if (Object.prototype.hasOwnProperty.call(currentEnv, key)) {
            const value = currentEnv[key];
            if (value !== undefined) {
              nextEnv[key] = value;
            }
          }
        });
        form.setFieldValue('env', nextEnv);
      } catch (err) {
        if (!active) return;
        setRequiredEnvVars([]);
        setEnvFields(undefined);
        form.setFieldValue('env', {});
        message.errorFrom(err, t('schedule.errorLoadFlowDetails'));
      } finally {
        if (active) setFlowDetailsLoading(false);
      }
    };
    void loadFlowDetailsEffect();
    return () => {
      active = false;
    };
  }, [selectedFlowId, form, projectById, t]);

  // ───────── handlers ─────────
  const handleRepositoryAliasesChange = (aliases: string[] | string): void => {
    const nextAliases = Array.isArray(aliases) ? aliases : aliases ? [aliases] : [];
    form.setFieldValue('repository_aliases', nextAliases);
    if (!nextAliases.includes(form.getFieldValue('flow_repository_alias'))) {
      form.setFieldValue('flow_repository_alias', nextAliases[0]);
    }
    setRepositoryAliasMapping(
      buildRepositoryAliasMapping({
        flowAliases: extractFlowRepositoryAliases(flowDetails),
        selectedAliases: nextAliases,
      }) || {},
    );
  };

  const handleFlowAliasMappingChange = (projectAlias: string, flowAlias: string): void => {
    setRepositoryAliasMapping((current) => {
      const currentEntries = Object.entries(current || {});
      const existingFlowAliasForProject = currentEntries.find(
        ([, existingProjectAlias]) => existingProjectAlias === projectAlias,
      )?.[0];
      const next = Object.fromEntries(
        Object.entries(current || {}).filter(
          ([existingFlowAlias, existingProjectAlias]) =>
            existingFlowAlias !== flowAlias && existingProjectAlias !== projectAlias,
        ),
      );
      if (flowAlias) {
        next[flowAlias] = projectAlias;
      } else if (existingFlowAliasForProject) {
        next[existingFlowAliasForProject] = '';
      }
      return next;
    });
  };

  const openCreateDialog = (): void => {
    setEditingSchedule(null);
    setSelectedFlowId(null);
    setRequiredEnvVars([]);
    setFlowDetails(null);
    setBranchOverridesOpen(false);
    setRepositoryMappingOpen(false);
    setRepositoryAliasMapping({});
    setCreateOpen(true);
    const project = projectById.get(selectedProjectId || '') || projects[0] || null;
    const defaultAliases = defaultRepositoryAliasesForFlow(project);
    form.setFieldsValue({
      project_id: selectedProjectId || undefined,
      target_branch: defaultBranchForProject(project),
      repository_aliases: defaultAliases,
      flow_repository_alias: defaultAliases[0],
      repository_branch_overrides: {},
      ai_session_mode: 'isolated_attempt_sessions',
      gate_mode: 'require_all_gates',
      overlap_strategy: 'skip',
      timezone: DEFAULT_TIMEZONE,
      env: {},
    });
  };

  const openEditDialog = (row: ScheduleRecord): void => {
    const flowId = flowIdByCanonicalName.get(row.flow_canonical_name) || EDITING_FLOW_SENTINEL;
    setEditingSchedule(row);
    setSelectedProjectId(row.project_id || null);
    setSelectedFlowId(flowId);
    setBranchOverridesOpen(false);
    setRepositoryMappingOpen(false);
    setCreateOpen(true);
    form.setFieldsValue({
      project_id: row.project_id,
      target_branch: row.target_branch,
      flow_id: flowId || undefined,
      feature_request: row.feature_request,
      ai_session_mode: 'isolated_attempt_sessions',
      publish_mode: row.publish_mode,
      gate_mode: row.gate_mode || 'require_all_gates',
      work_branch: row.work_branch || undefined,
      repository_aliases: row.repository_aliases || [],
      repository_alias_mapping: row.repository_alias_mapping || {},
      flow_repository_alias: row.flow_repository_alias || undefined,
      repository_branch_overrides: row.repository_branch_overrides || {},
      env: parseEnvJson(row.env_json),
      debug_mode: Boolean(row.debug_mode),
      cron_expr: row.cron_expr,
      timezone: row.timezone || DEFAULT_TIMEZONE,
      overlap_strategy: row.overlap_strategy || 'skip',
    });
    setRepositoryAliasMapping(row.repository_alias_mapping || {});
  };

  const closeDialog = (): void => {
    setCreateOpen(false);
    setEditingSchedule(null);
    setSelectedFlowId(null);
    setRequiredEnvVars([]);
    setBranchOverridesOpen(false);
    setRepositoryMappingOpen(false);
    form.resetFields();
  };

  // ───────── helper used by list slice on initial load ─────────
  // Sets default project fields if no project was selected yet; called by useScheduleList
  // immediately after loading active projects from API.
  const applyInitialProjectFields = (firstProject: PipelineProject | null): void => {
    if (selectedProjectId || !firstProject) return;
    setSelectedProjectId(firstProject.id);
    form.setFieldValue('project_id', firstProject.id);
    form.setFieldValue('target_branch', defaultBranchForProject(firstProject));
    const defaultAliases = defaultRepositoryAliasesForFlow(firstProject);
    form.setFieldValue('repository_aliases', defaultAliases);
    form.setFieldValue('flow_repository_alias', defaultAliases[0]);
  };

  return {
    form,
    createOpen,
    setCreateOpen,
    editingSchedule,
    setEditingSchedule,
    selectedFlowId,
    setSelectedFlowId,
    flowDetails,
    flowDetailsLoading,
    requiredEnvVars,
    envFields,
    branchOverridesOpen,
    setBranchOverridesOpen,
    repositoryMappingOpen,
    setRepositoryMappingOpen,
    repositoryAliasMapping,
    setRepositoryAliasMapping,
    publishModeSelectOptions,
    publishModeValue,
    repositoryAliasesValue,
    selectedProjectRepositories,
    selectedProjectRepositoryOptions,
    selectedScheduleRepositories,
    selectedProjectIsMultirepository,
    selectedProjectAliasOptionsForMapping,
    selectedProjectAliasOptionsForArtifacts,
    flowAliasOptionsForMapping,
    flowAliasByProjectAlias,
    showProjectArtifactsRepositorySelect,
    selectedFlowIsMultirepository,
    selectedFlowIsSingleRepository,
    repositoryMappingState,
    flowOptions,
    flowIdByCanonicalName,
    handleRepositoryAliasesChange,
    handleFlowAliasMappingChange,
    openCreateDialog,
    openEditDialog,
    closeDialog,
    defaultRepositoryAliasesForFlow,
    applyInitialProjectFields,
    parseEnvJson,
  };
}

// re-export types for callers that import via the implementation module
export type {
  UseScheduleFormArgs,
  UseScheduleFormResult,
} from './useScheduleForm.types';
