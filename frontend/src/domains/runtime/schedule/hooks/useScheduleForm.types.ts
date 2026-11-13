/**
 * Типы для useScheduleForm (вынесено, чтобы хук оставался ≤500 строк — R1).
 */

import type { FormInstance } from 'antd';
import type { EnvField } from '@shared/lib/envVariables';
import type { toPublishModeSelectOptions } from '@shared/index';
import type { PipelineProject, PipelineFlow } from '@domains/project/pipeline';
import type { RepositoryMappingState } from '@domains/runtime/lib';
import type {
  ScheduleRecord,
  FlowOption,
  RepositoryAliasMapping,
} from '../model';
import type {
  defaultRepositoryAliasesForFlow as _defaultRepositoryAliasesForFlow,
  parseEnvJson as _parseEnvJson,
} from './scheduleConstants';

export interface UseScheduleFormArgs {
  projects: PipelineProject[];
  flows: PipelineFlow[];
  projectById: Map<string, PipelineProject>;
  selectedProjectId: string | null;
  setSelectedProjectId: (value: string | null) => void;
}

export interface UseScheduleFormResult {
  form: FormInstance;
  // dialog state
  createOpen: boolean;
  setCreateOpen: (value: boolean) => void;
  editingSchedule: ScheduleRecord | null;
  setEditingSchedule: (value: ScheduleRecord | null) => void;
  // selectors
  selectedFlowId: string | null;
  setSelectedFlowId: (value: string | null) => void;
  flowDetails: PipelineFlow | null;
  flowDetailsLoading: boolean;
  flowDetailsReady: boolean;
  flowDetailsError: string;
  retryFlowDetails: () => void;
  handleProjectChange: (projectId: string | null) => void;
  requiredEnvVars: string[];
  envFields?: EnvField[];
  branchOverridesOpen: boolean;
  setBranchOverridesOpen: (updater: (value: boolean) => boolean) => void;
  repositoryMappingOpen: boolean;
  setRepositoryMappingOpen: (updater: (value: boolean) => boolean) => void;
  repositoryAliasMapping: RepositoryAliasMapping;
  setRepositoryAliasMapping: (
    updater: RepositoryAliasMapping | ((prev: RepositoryAliasMapping) => RepositoryAliasMapping),
  ) => void;
  publishModeSelectOptions: ReturnType<typeof toPublishModeSelectOptions>;
  publishModeValue: string | undefined;
  repositoryAliasesValue: string[] | undefined;
  // derived form markers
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
  flowOptions: FlowOption[];
  flowIdByCanonicalName: Map<string, string>;
  // actions
  handleRepositoryAliasesChange: (aliases: string[] | string) => void;
  handleFlowAliasMappingChange: (projectAlias: string, flowAlias: string) => void;
  openCreateDialog: () => void;
  openEditDialog: (row: ScheduleRecord) => void;
  closeDialog: () => void;
  // helpers exposed for list slice
  defaultRepositoryAliasesForFlow: typeof _defaultRepositoryAliasesForFlow;
  applyInitialProjectFields: (firstProject: PipelineProject | null) => void;
  parseEnvJson: typeof _parseEnvJson;
}
