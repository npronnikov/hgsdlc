/**
 * useRunLaunch — композитор состояния страницы RunLaunch.
 *
 * Связывает два среза:
 *   - useRunLaunchForm — antd Form, выбранные project/flow, launchConfig
 *     (flow details + skills + subagents + flowSnapshot), env-vars, repository
 *     mapping, derived-маркеры (multirepo, missing-provider, canLaunch, …).
 *   - useRunLaunchActions — handleLaunch (createRun + Idempotency-Key) и
 *     handleLaunchShortcut (Cmd/Ctrl+Enter).
 *
 * Контракт `useRunLaunch()` сохранён 1:1: UI-компоненты (RunLaunchPage + секции)
 * не должны ломаться. Машиная граница ui→api: оба среза ходят только через
 * api/runLaunchApi. Хук отправки хранит ключ и тело запроса для сетевого повтора.
 *
 * Чистые хелперы (parseFlowSnapshot, mergeRepositoryAliasMappingForSelection, …)
 * вынесены в runLaunchHelpers, чтобы избежать циклических импортов между
 * композитором и под-хуками.
 */

import { useState } from 'react';
import type { FormInstance } from 'antd';
import type { toPublishModeSelectOptions, usePublishModesQuery } from '@shared/index';
import type { PipelineProject, PipelineFlow } from '@domains/project/pipeline';
import { buildRepositoryLaunchPayload } from '@domains/project/pipeline';
import type { RepositoryMappingState } from '@domains/runtime/lib';
import type {
  LaunchConfig,
  NamedOption,
  FlowOption,
  RepositoryAliasMapping,
} from '../model';
import {
  useRunLaunchForm,
  type RepositoryOption,
} from './useRunLaunchForm';
import { useRunLaunchActions } from './useRunLaunchActions';
import { useRunModelPreflight, type UseRunModelPreflightResult } from './useRunModelPreflight';
import { useMcpPreflight, type UseMcpPreflightResult } from './useMcpPreflight';

// re-export public surface expected by consumers (hooks/index.ts → ../index.ts)
export type { RepositoryOption };

export interface UseRunLaunchResult {
  form: FormInstance;
  projects: PipelineProject[];
  flows: PipelineFlow[];
  projectOptions: NamedOption[];
  flowOptions: FlowOption[];
  launchConfig: LaunchConfig;
  requiredEnvVars: string[];
  selectedProjectId: string | null;
  selectedFlowId: string | null;
  selectedFlowCanonical: string | null;
  selectedProject: PipelineProject | null;
  publishModes: ReturnType<typeof usePublishModesQuery>;
  requestedProjectUnavailable: boolean;
  cancelPrefill: () => void;
  publishModeSelectOptions: ReturnType<typeof toPublishModeSelectOptions>;
  repositoryAliasMapping: RepositoryAliasMapping;
  branchOverridesOpen: boolean;
  repositoryMappingOpen: boolean;
  launching: boolean;
  retryAvailable: boolean;
  selectedProjectMissingProvider: boolean;
  selectedProjectIsMultirepo: boolean;
  selectedFlowIsMultirepository: boolean;
  selectedFlowIsSingleRepository: boolean;
  useMultipleRepositorySelection: boolean;
  selectedFlowRequiresMultirepoProject: boolean;
  selectedFlowHasTooManyAliases: boolean;
  selectedProjectRepositoryOptions: RepositoryOption[];
  selectedProjectRepositories: { alias: string; default_branch: string }[];
  repositoryMappingState: RepositoryMappingState | null;
  flowAliasByProjectAlias: Record<string, string>;
  selectedProjectAliasOptionsForMapping: { value: string; label: string }[];
  selectedProjectAliasOptionsForArtifacts: { value: string; label: string }[];
  flowAliasOptionsForMapping: { value: string; label: string }[];
  showProjectArtifactsRepositorySelect: boolean;
  showRepositoryAliasSummary: boolean;
  canLaunch: boolean;
  modelPreflight: UseRunModelPreflightResult;
  mcpPreflight: UseMcpPreflightResult;
  projectIdValue: string | null | undefined;
  featureRequestValue: string | null | undefined;
  publishModeValue: string | null | undefined;
  aiSessionModeValue: string | null | undefined;
  selectedRepositoryAliasesValue: string[] | undefined;
  flowRepositoryAliasValue: string | null | undefined;
  repositoryBranchOverridesValue: Record<string, string> | undefined;
  setBranchOverridesOpen: (updater: (value: boolean) => boolean) => void;
  setRepositoryMappingOpen: (updater: (value: boolean) => boolean) => void;
  handleProjectChange: (value: string) => void;
  handleFlowChange: (value: string) => void;
  handleRepositoryAliasesChange: (aliases: string[]) => void;
  handleFlowAliasMappingChange: (projectAlias: string, flowAlias: string) => void;
  handleLaunch: () => Promise<void>;
  handleNewLaunch: () => Promise<void>;
  handleLaunchShortcut: (
    event: {
      key: string;
      metaKey: boolean;
      ctrlKey: boolean;
      preventDefault: () => void;
    },
  ) => void;
}

export function useRunLaunch(): UseRunLaunchResult {
  // shared selection state lives in composer — both form & actions need it
  const [selectedProjectId, setSelectedProjectId] = useState<string | null>(null);
  const [selectedFlowId, setSelectedFlowId] = useState<string | null>(null);
  const [selectedFlowCanonical, setSelectedFlowCanonical] = useState<string | null>(null);

  const form = useRunLaunchForm({
    selectedProjectId,
    setSelectedProjectId,
    selectedFlowId,
    setSelectedFlowId,
    setSelectedFlowCanonical,
  });

  const modelPreflight = useRunModelPreflight({
    form: form.form,
    projectId: selectedProjectId,
    flowCanonicalName: selectedFlowCanonical,
  });

  const mcpPreflight = useMcpPreflight({
    projectId: selectedProjectId,
    flowCanonicalName: selectedFlowCanonical,
  });

  const actions = useRunLaunchActions({
    form: form.form,
    launchConfig: form.launchConfig,
    projects: form.projects,
    selectedFlowCanonical,
    repositoryAliasMapping: form.repositoryAliasMapping,
    setRepositoryMappingOpen: form.setRepositoryMappingOpen,
    canLaunch: form.canLaunch && modelPreflight.ready && mcpPreflight.ready,
    modelPreflight,
  });

  return {
    form: form.form,
    projects: form.projects,
    flows: form.flows,
    projectOptions: form.projectOptions,
    flowOptions: form.flowOptions,
    launchConfig: form.launchConfig,
    requiredEnvVars: form.requiredEnvVars,
    selectedProjectId,
    selectedFlowId,
    selectedFlowCanonical,
    selectedProject: form.selectedProject,
    publishModes: form.publishModes,
    requestedProjectUnavailable: form.requestedProjectUnavailable,
    cancelPrefill: form.cancelPrefill,
    publishModeSelectOptions: form.publishModeSelectOptions,
    repositoryAliasMapping: form.repositoryAliasMapping,
    branchOverridesOpen: form.branchOverridesOpen,
    repositoryMappingOpen: form.repositoryMappingOpen,
    launching: actions.launching,
    retryAvailable: actions.retryAvailable,
    selectedProjectMissingProvider: form.selectedProjectMissingProvider,
    selectedProjectIsMultirepo: form.selectedProjectIsMultirepo,
    selectedFlowIsMultirepository: form.selectedFlowIsMultirepository,
    selectedFlowIsSingleRepository: form.selectedFlowIsSingleRepository,
    useMultipleRepositorySelection: form.useMultipleRepositorySelection,
    selectedFlowRequiresMultirepoProject: form.selectedFlowRequiresMultirepoProject,
    selectedFlowHasTooManyAliases: form.selectedFlowHasTooManyAliases,
    selectedProjectRepositoryOptions: form.selectedProjectRepositoryOptions,
    selectedProjectRepositories: form.selectedProjectRepositories,
    repositoryMappingState: form.repositoryMappingState,
    flowAliasByProjectAlias: form.flowAliasByProjectAlias,
    selectedProjectAliasOptionsForMapping: form.selectedProjectAliasOptionsForMapping,
    selectedProjectAliasOptionsForArtifacts: form.selectedProjectAliasOptionsForArtifacts,
    flowAliasOptionsForMapping: form.flowAliasOptionsForMapping,
    showProjectArtifactsRepositorySelect: form.showProjectArtifactsRepositorySelect,
    showRepositoryAliasSummary: form.showRepositoryAliasSummary,
    canLaunch: form.canLaunch && modelPreflight.ready && mcpPreflight.ready,
    modelPreflight,
    mcpPreflight,
    projectIdValue: form.projectIdValue,
    featureRequestValue: form.featureRequestValue,
    publishModeValue: form.publishModeValue,
    aiSessionModeValue: form.aiSessionModeValue,
    selectedRepositoryAliasesValue: form.selectedRepositoryAliasesValue,
    flowRepositoryAliasValue: form.flowRepositoryAliasValue,
    repositoryBranchOverridesValue: form.repositoryBranchOverridesValue,
    setBranchOverridesOpen: form.setBranchOverridesOpen,
    setRepositoryMappingOpen: form.setRepositoryMappingOpen,
    handleProjectChange: form.handleProjectChange,
    handleFlowChange: form.handleFlowChange,
    handleRepositoryAliasesChange: form.handleRepositoryAliasesChange,
    handleFlowAliasMappingChange: form.handleFlowAliasMappingChange,
    handleLaunch: actions.handleLaunch,
    handleNewLaunch: actions.handleNewLaunch,
    handleLaunchShortcut: actions.handleLaunchShortcut,
  };
}

// re-export shared helper used by sibling UI components (kept for backward compat)
export { buildRepositoryLaunchPayload };
