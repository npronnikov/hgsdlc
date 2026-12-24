/**
 * useRunLaunchForm — состояние формы RunLaunch + загрузка данных + derived options.
 *
 * Срез из god-хука useRunLaunch: antd Form, выбранные project/flow, launchConfig
 * (flow details + skills + subagents + flowSnapshot), env-vars, repository mapping,
 * все derived-маркеры (multirepo, missing-provider, canLaunch, и т.д.).
 *
 * Не делает submit прогона — это useRunLaunchActions. Машиная граница ui→api:
 * хук ходит только через api/runLaunchApi.
 */

import { useEffect, useMemo, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { Form } from 'antd';
import {
  message,
  getFirstEnabledPublishMode,
  usePublishModesQuery,
  toPublishModeSelectOptions,
} from '@shared/index';
import {
  isMultirepositoryFlow,
  projectRepositories,
  type PipelineProject,
  type PipelineFlow,
} from '@domains/project/pipeline';
import {
  buildRepositoryMappingState,
  extractFlowRepositoryAliases,
  type RepositoryMappingState,
} from '@domains/runtime/lib';
import { collectRequiredEnvVarsFromNodes } from '@shared/lib/envVariables';
import {
  fetchProjects,
  fetchFlows,
  fetchFlowDetails,
  fetchRuntimeSettings,
} from '../api';
import type {
  LaunchConfig,
  NamedOption,
  FlowOption,
  RepositoryAliasMapping,
} from '../model';
import {
  normalizeAgent,
  parseFlowSnapshot,
  buildDefaultRepositoryAliasMapping,
  mergeRepositoryAliasMappingForSelection,
  defaultRepositoryAliasesForFlow,
} from './runLaunchHelpers';
import { useRunLaunchPrefill } from './useRunLaunchPrefill';
import type {
  UseRunLaunchFormArgs,
  UseRunLaunchFormResult,
  RepositoryOption,
} from './useRunLaunchForm.types';

const EMPTY_LAUNCH_CONFIG: LaunchConfig = {
  loading: false,
  flow: null,
  skills: [],
  subagents: [],
  flowSnapshot: null,
};

export function useRunLaunchForm(args: UseRunLaunchFormArgs): UseRunLaunchFormResult {
  const {
    selectedProjectId,
    setSelectedProjectId,
    selectedFlowId,
    setSelectedFlowId,
    setSelectedFlowCanonical,
  } = args;

  const [searchParams] = useSearchParams();
  const { t } = useTranslation();
  const [form] = Form.useForm();
  const [requestedProjectUnavailable, setRequestedProjectUnavailable] = useState(false);
  const [projects, setProjects] = useState<PipelineProject[]>([]);
  const [flows, setFlows] = useState<PipelineFlow[]>([]);
  const [launchConfig, setLaunchConfig] = useState<LaunchConfig>(EMPTY_LAUNCH_CONFIG);
  const [requiredEnvVars, setRequiredEnvVars] = useState<string[]>([]);
  const [branchOverridesOpen, setBranchOverridesOpen] = useState(false);
  const [repositoryMappingOpen, setRepositoryMappingOpen] = useState(false);
  const [repositoryAliasMapping, setRepositoryAliasMapping] = useState<RepositoryAliasMapping>({});

  const projectIdValue = Form.useWatch('project_id', form) as string | undefined;
  const featureRequestValue = Form.useWatch('feature_request', form) as string | undefined;
  const publishModeValue = Form.useWatch('publish_mode', form) as string | undefined;
  const aiSessionModeValue = Form.useWatch('ai_session_mode', form) as string | undefined;
  const selectedRepositoryAliasesValue = Form.useWatch('repository_aliases', form) as
    | string[]
    | undefined;
  const flowRepositoryAliasValue = Form.useWatch('flow_repository_alias', form) as
    | string
    | undefined;
  const repositoryBranchOverridesValue = Form.useWatch('repository_branch_overrides', form) as
    | Record<string, string>
    | undefined;

  const publishModes = usePublishModesQuery('run_launch', projectIdValue);
  const publishModeOptions = publishModes.options;
  const publishModeSelectOptions = useMemo(
    () => toPublishModeSelectOptions(publishModeOptions),
    [publishModeOptions],
  );

  // ───────── initial data load ─────────
  useEffect(() => {
    const loadData = async () => {
      try {
        const [projectData, flowData, runtimeSettingsData] = await Promise.all([
          fetchProjects(),
          fetchFlows(),
          fetchRuntimeSettings(),
        ]);
        const activeProjects = (projectData || []).filter(
          (project) => String(project?.status || '').toLowerCase() === 'active',
        );
        setProjects(activeProjects);
        const runtimeCodingAgent = normalizeAgent(
          (runtimeSettingsData as { coding_agent?: unknown } | null)?.coding_agent,
        );
        const publishedFlows = (flowData || []).filter(
          (flow) =>
            flow.status === 'published' &&
            (!flow.lifecycle_status || flow.lifecycle_status === 'active'),
        );
        const compatibleFlows = runtimeCodingAgent
          ? publishedFlows.filter(
              (flow) => normalizeAgent(flow?.coding_agent) === runtimeCodingAgent,
            )
          : publishedFlows;
        setFlows(compatibleFlows);

        const paramProjectId = searchParams.get('projectId');
        const paramProjectIsActive = activeProjects.some((project) => project.id === paramProjectId);
        const unavailable = paramProjectId !== null && !paramProjectIsActive;
        setRequestedProjectUnavailable(unavailable);
        const initialProjectId = unavailable ? null : (paramProjectId ?? activeProjects[0]?.id ?? null);
        setSelectedProjectId(initialProjectId);
        setSelectedFlowId(null);
        setSelectedFlowCanonical(null);

        const initialProject = activeProjects.find((project) => project.id === initialProjectId);
        const defaultAliases = defaultRepositoryAliasesForFlow(initialProject);
        form.setFieldsValue({
          project_id: initialProjectId || undefined,
          repository_aliases: defaultAliases,
          flow_repository_alias: defaultAliases[0],
          repository_branch_overrides: {},
          ai_session_mode: 'isolated_attempt_sessions',
          gate_mode: 'require_all_gates',
        });
      } catch (err) {
        message.errorFrom(err, t('runLaunch.errorLoadData'));
      }
    };
    loadData();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // ───────── reset repository_aliases при смене project ─────────
  useEffect(() => {
    if (!selectedProjectId) return;
    const project = projects.find((item) => item.id === selectedProjectId);
    if (project) {
      const aliases = defaultRepositoryAliasesForFlow(project);
      // Ant Design can mistake shared validation metadata for a circular reference
      // when setFieldValue follows setFieldsValue on the same field.
      form.setFieldsValue({ repository_aliases: aliases, flow_repository_alias: aliases[0] });
      // Replace the override map entirely, since setFieldsValue merges objects.
      form.setFieldValue('repository_branch_overrides', {});
    }
  }, [selectedProjectId, projects, form]);

  // ───────── publish_mode по умолчанию ─────────
  useEffect(() => {
    const selectedMode = (publishModeOptions || []).find((item) => item.value === publishModeValue);
    const nextPublishMode = getFirstEnabledPublishMode(publishModeOptions);
    if ((!publishModeValue || !selectedMode || selectedMode.enabled === false) && nextPublishMode) {
      form.setFieldsValue({ publish_mode: nextPublishMode });
    }
  }, [form, publishModeOptions, publishModeValue]);

  // ───────── загрузка flow details при смене selectedFlowId ─────────
  useEffect(() => {
    if (!selectedFlowId) {
      setLaunchConfig(EMPTY_LAUNCH_CONFIG);
      setRequiredEnvVars([]);
      form.setFieldValue('env', {});
      return;
    }
    const flow = flows.find((item) => item.flow_id === selectedFlowId);
    if (flow?.canonical_name) {
      setSelectedFlowCanonical(flow.canonical_name);
    }
    let active = true;
    const context = { projectId: projectIdValue ?? null, flowId: selectedFlowId };
    const loadLaunchConfig = async () => {
      try {
        setLaunchConfig((prev) => ({ ...prev, ...context, loading: true, error: false }));
        const flowDetails = await fetchFlowDetails(selectedFlowId);
        if (!active) return;
        const { snapshot, rawNodes } = parseFlowSnapshot(flowDetails.flow_yaml);
        const keys = collectRequiredEnvVarsFromNodes(rawNodes);
        const skills = Array.from(
          new Set(rawNodes.flatMap((node) => (node.skill_refs as string[]) || [])),
        );
        const subagents = Array.from(
          new Set(rawNodes.flatMap((node) => (node.subagent_refs as string[]) || [])),
        );
        const multirepository = isMultirepositoryFlow(flowDetails);
        const flowAliases = extractFlowRepositoryAliases(flowDetails);
        const project = projects.find((item) => item.id === projectIdValue);
        const selectedRepositoryAliases = defaultRepositoryAliasesForFlow(project);
        form.setFieldsValue({
          repository_aliases: selectedRepositoryAliases,
          flow_repository_alias: selectedRepositoryAliases[0],
        });
        setRepositoryAliasMapping(
          buildDefaultRepositoryAliasMapping(flowAliases, selectedRepositoryAliases),
        );
        setRepositoryMappingOpen(false);
        setRequiredEnvVars(keys);
        setLaunchConfig({
          ...context,
          loading: false,
          flow: flowDetails,
          multirepository,
          skills,
          subagents,
          flowSnapshot: snapshot,
        });
      } catch (err) {
        if (!active) return;
        message.errorFrom(err, t('runLaunch.errorLoadConfig'));
        setRequiredEnvVars([]);
        setLaunchConfig({ ...EMPTY_LAUNCH_CONFIG, ...context, error: true });
      }
    };
    void loadLaunchConfig();
    return () => { active = false; };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [form, selectedFlowId, flows, projects, projectIdValue]);

  // ───────── derived options ─────────
  const projectOptions = useMemo<NamedOption[]>(
    () => projects.map((project) => ({ value: project.id, label: project.name || project.id })),
    [projects],
  );
  const flowOptions = useMemo<FlowOption[]>(
    () =>
      flows.map((flow) => ({
        value: flow.flow_id,
        label: flow.canonical_name || flow.flow_id,
        canonicalName: flow.canonical_name || '',
      })),
    [flows],
  );

  const selectedProject = useMemo<PipelineProject | null>(
    () => projects.find((item) => item.id === projectIdValue) || null,
    [projectIdValue, projects],
  );
  const selectedProjectMissingProvider = Boolean(
    selectedProject && !(selectedProject as { scm_provider_id?: string }).scm_provider_id,
  );
  const selectedProjectIsMultirepo = projectRepositories(selectedProject).length > 1;

  const selectedFlowSummary = useMemo<PipelineFlow | null>(
    () => flows.find((item) => item.flow_id === selectedFlowId) || null,
    [flows, selectedFlowId],
  );
  const selectedFlowIsMultirepository = Boolean(
    launchConfig?.flow ? launchConfig?.multirepository : selectedFlowSummary?.multirepository,
  );
  const selectedFlowIsSingleRepository = Boolean(
    selectedFlowId && (launchConfig?.flow || selectedFlowSummary) && !selectedFlowIsMultirepository,
  );
  const useMultipleRepositorySelection = selectedProjectIsMultirepo;
  const selectedFlowRequiresMultirepoProject = Boolean(
    selectedFlowIsMultirepository && selectedProject && !selectedProjectIsMultirepo,
  );

  const selectedProjectRepositoryOptions = useMemo<RepositoryOption[]>(() => {
    return projectRepositories(selectedProject).map((repository) => {
      const defaultBranch = repository?.default_branch || 'main';
      return {
        value: repository.alias,
        label: repository.alias,
        tagLabel: `repo:${repository.alias}->branch(${defaultBranch})`,
      };
    });
  }, [selectedProject]);

  const selectedRepositoryAliasList = useMemo(
    () =>
      (Array.isArray(selectedRepositoryAliasesValue) ? selectedRepositoryAliasesValue : [])
        .map((alias) => String(alias || '').trim())
        .filter(Boolean),
    [selectedRepositoryAliasesValue],
  );

  const selectedProjectRepositories = useMemo(() => {
    const selectedAliasValues = Array.isArray(selectedRepositoryAliasesValue)
      ? selectedRepositoryAliasesValue
      : ((): string[] => {
          const project = selectedProject as
            | { repositories?: { alias?: string }[] }
            | null;
          return (project?.repositories || []).map((repo) => repo.alias || '');
        })();
    const selectedAliases = new Set(selectedAliasValues);
    return projectRepositories(selectedProject).filter((repository) =>
      selectedAliases.has(repository.alias),
    );
  }, [selectedProject, selectedRepositoryAliasesValue]);

  const repositoryMappingState = useMemo<RepositoryMappingState | null>(() => {
    if (!launchConfig?.multirepository) return null;
    return buildRepositoryMappingState({
      flowAliases: extractFlowRepositoryAliases(launchConfig?.flow),
      selectedAliases: selectedRepositoryAliasesValue || [],
      mapping: repositoryAliasMapping,
    });
  }, [
    launchConfig?.flow,
    launchConfig?.multirepository,
    repositoryAliasMapping,
    selectedRepositoryAliasesValue,
  ]);

  const flowAliasByProjectAlias = useMemo(() => {
    const entries = Object.entries(repositoryMappingState?.effectiveMapping || {});
    return Object.fromEntries(entries.map(([flowAlias, projectAlias]) => [projectAlias, flowAlias]));
  }, [repositoryMappingState?.effectiveMapping]);

  const selectedFlowHasTooManyAliases = Boolean(
    launchConfig?.multirepository &&
      !selectedFlowRequiresMultirepoProject &&
      (repositoryMappingState?.flowAliases?.length || 0) > selectedProjectRepositories.length,
  );

  const selectedProjectAliasOptionsForMapping = useMemo(
    () =>
      selectedProjectRepositories.map((repository) => ({
        value: repository.alias,
        label: repository.alias,
      })),
    [selectedProjectRepositories],
  );
  const selectedProjectAliasOptionsForArtifacts = selectedProjectAliasOptionsForMapping;

  const flowAliasOptionsForMapping = useMemo(
    () =>
      (repositoryMappingState?.flowAliases || []).map((alias) => ({ value: alias, label: alias })),
    [repositoryMappingState?.flowAliases],
  );

  const showProjectArtifactsRepositorySelect =
    selectedFlowIsSingleRepository && selectedRepositoryAliasList.length > 1;
  const showRepositoryAliasSummary =
    selectedProjectRepositories.length > 0 &&
    (selectedFlowHasTooManyAliases ||
      selectedFlowRequiresMultirepoProject ||
      selectedFlowIsMultirepository);

  const canLaunch = Boolean(
    projectIdValue &&
      selectedFlowId &&
      featureRequestValue?.trim() &&
      aiSessionModeValue &&
      publishModeValue &&
      !selectedProjectMissingProvider &&
      !selectedFlowRequiresMultirepoProject &&
      !selectedFlowHasTooManyAliases &&
      selectedRepositoryAliasList.length > 0 &&
      (!selectedFlowIsSingleRepository ||
        selectedRepositoryAliasList.length <= 1 ||
        selectedRepositoryAliasList.includes(flowRepositoryAliasValue as string)),
  );

  // ───────── form-side handlers ─────────
  const handleProjectChange = (value: string): void => {
    setSelectedProjectId(value);
    // Биндинги внешних гейтов привязаны к команде проекта: после смены проекта
    // (в т.ч. префилл из retry-рана) прошлый выбор чужой команды невалиден
    form.setFieldsValue({ project_id: value, external_gate_bindings: undefined });
  };

  const handleFlowChange = (value: string): void => {
    setSelectedFlowId(value);
    const flow = flows.find((item) => item.flow_id === value);
    setSelectedFlowCanonical(flow?.canonical_name || null);
    form.setFieldsValue({ flow_id: value });
  };

  const handleRepositoryAliasesChange = (aliases: string[]): void => {
    const flowAliases = extractFlowRepositoryAliases(launchConfig?.flow);
    setRepositoryAliasMapping((current) =>
      mergeRepositoryAliasMappingForSelection({
        flowAliases,
        selectedAliases: aliases,
        mapping: current,
      }),
    );
    if (!Array.isArray(aliases) || aliases.length === 0) {
      form.setFieldsValue({ flow_repository_alias: undefined });
      return;
    }
    if (!aliases.includes(form.getFieldValue('flow_repository_alias'))) {
      form.setFieldsValue({ flow_repository_alias: aliases[0] });
    }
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

  // Префилл из ?retryRunId= — последним хуком: его эффекты обязаны выполняться
  // после сбрасывающих эффектов формы выше (порядок вызова = порядок эффектов).
  const cancelPrefill = useRunLaunchPrefill({
    form,
    projects,
    flows,
    launchConfig,
    selectedFlowId,
    projectIdValue,
    publishModeOptions,
    handleProjectChange,
    handleFlowChange,
    handleRepositoryAliasesChange,
    setBranchOverridesOpen,
    setRepositoryAliasMapping,
  });

  return {
    form,
    projects,
    flows,
    launchConfig,
    requiredEnvVars,
    selectedProject,
    repositoryAliasMapping,
    setRepositoryAliasMapping,
    branchOverridesOpen,
    setBranchOverridesOpen,
    repositoryMappingOpen,
    setRepositoryMappingOpen,
    publishModes,
    requestedProjectUnavailable,
    cancelPrefill,
    publishModeSelectOptions,
    projectIdValue,
    featureRequestValue,
    publishModeValue,
    aiSessionModeValue,
    selectedRepositoryAliasesValue,
    flowRepositoryAliasValue,
    repositoryBranchOverridesValue,
    projectOptions,
    flowOptions,
    selectedProjectMissingProvider,
    selectedProjectIsMultirepo,
    selectedFlowIsMultirepository,
    selectedFlowIsSingleRepository,
    useMultipleRepositorySelection,
    selectedFlowRequiresMultirepoProject,
    selectedFlowHasTooManyAliases,
    selectedProjectRepositoryOptions,
    selectedProjectRepositories,
    repositoryMappingState,
    flowAliasByProjectAlias,
    selectedProjectAliasOptionsForMapping,
    selectedProjectAliasOptionsForArtifacts,
    flowAliasOptionsForMapping,
    showProjectArtifactsRepositorySelect,
    showRepositoryAliasSummary,
    canLaunch,
    handleProjectChange,
    handleFlowChange,
    handleRepositoryAliasesChange,
    handleFlowAliasMappingChange,
  };
}

// re-export types for callers that import via the implementation module
export type {
  UseRunLaunchFormArgs,
  UseRunLaunchFormResult,
  RepositoryOption,
} from './useRunLaunchForm.types';
