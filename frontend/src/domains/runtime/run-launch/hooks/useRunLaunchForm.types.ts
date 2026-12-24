/**
 * Типы для useRunLaunchForm (вынесено, чтобы хук оставался ≤500 строк — R1).
 */

import type { FormInstance } from 'antd';
import type { toPublishModeSelectOptions, usePublishModesQuery } from '@shared/index';
import type { PipelineProject, PipelineFlow } from '@domains/project/pipeline';
import type { RepositoryMappingState } from '@domains/runtime/lib';
import type {
  LaunchConfig,
  NamedOption,
  FlowOption,
  RepositoryAliasMapping,
} from '../model';

export interface RepositoryOption {
  value: string;
  label: string;
  tagLabel: string;
}

export interface UseRunLaunchFormArgs {
  selectedProjectId: string | null;
  setSelectedProjectId: (value: string | null) => void;
  selectedFlowId: string | null;
  setSelectedFlowId: (value: string | null) => void;
  setSelectedFlowCanonical: (value: string | null) => void;
}

export interface UseRunLaunchFormResult {
  form: FormInstance;
  // data
  projects: PipelineProject[];
  flows: PipelineFlow[];
  launchConfig: LaunchConfig;
  requiredEnvVars: string[];
  // selectors
  selectedProject: PipelineProject | null;
  repositoryAliasMapping: RepositoryAliasMapping;
  setRepositoryAliasMapping: (
    updater:
      | RepositoryAliasMapping
      | ((prev: RepositoryAliasMapping) => RepositoryAliasMapping),
  ) => void;
  branchOverridesOpen: boolean;
  setBranchOverridesOpen: (updater: (value: boolean) => boolean) => void;
  repositoryMappingOpen: boolean;
  setRepositoryMappingOpen: (updater: (value: boolean) => boolean) => void;
  publishModes: ReturnType<typeof usePublishModesQuery>;
  requestedProjectUnavailable: boolean;
  cancelPrefill: () => void;
  publishModeSelectOptions: ReturnType<typeof toPublishModeSelectOptions>;
  // form watches
  projectIdValue: string | null | undefined;
  featureRequestValue: string | null | undefined;
  publishModeValue: string | null | undefined;
  aiSessionModeValue: string | null | undefined;
  selectedRepositoryAliasesValue: string[] | undefined;
  flowRepositoryAliasValue: string | null | undefined;
  repositoryBranchOverridesValue: Record<string, string> | undefined;
  // derived options
  projectOptions: NamedOption[];
  flowOptions: FlowOption[];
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
  // handlers (form-side)
  handleProjectChange: (value: string) => void;
  handleFlowChange: (value: string) => void;
  handleRepositoryAliasesChange: (aliases: string[]) => void;
  handleFlowAliasMappingChange: (projectAlias: string, flowAlias: string) => void;
}
