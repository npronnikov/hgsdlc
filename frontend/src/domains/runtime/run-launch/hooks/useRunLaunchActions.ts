/**
 * useRunLaunchActions — submit прогона + Idempotency-Key + error handling.
 *
 * Срез из god-хука useRunLaunch: handleLaunch (validateFields → createRun →
 * writeLastRunId → navigate) и handleLaunchShortcut (Cmd/Ctrl+Enter).
 *
 */

import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { createElement, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import type { FormInstance } from 'antd';
import { ApiRequestError, idempotencyHeader, message, isFormValidationError, writeLastRunId } from '@shared/index';
import type { PipelineProject } from '@domains/project/pipeline';
import {
  buildRepositoryMappingState,
  extractFlowRepositoryAliases,
} from '@domains/runtime/lib';
import { createRun, type CreateRunArgs, type RunLaunchSubmission } from '../api';
import type {
  LaunchConfig,
  RepositoryAliasMapping,
  RunModelPreflightResponse,
  RunLaunchFormValues,
} from '../model';

export interface UseRunLaunchActionsArgs {
  form: FormInstance;
  launchConfig: LaunchConfig;
  projects: PipelineProject[];
  selectedFlowCanonical: string | null;
  repositoryAliasMapping: RepositoryAliasMapping;
  setRepositoryMappingOpen: (updater: (value: boolean) => boolean) => void;
  canLaunch: boolean;
  modelPreflight: {
    data: RunModelPreflightResponse | null;
    ready: boolean;
    retry: () => void;
  };
}

export interface UseRunLaunchActionsResult {
  launching: boolean;
  retryAvailable: boolean;
  handleNewLaunch: () => Promise<void>;
  handleLaunch: () => Promise<void>;
  handleLaunchShortcut: (
    event: {
      key: string;
      metaKey: boolean;
      ctrlKey: boolean;
      preventDefault: () => void;
    },
  ) => void;
}

export function useRunLaunchActions(args: UseRunLaunchActionsArgs): UseRunLaunchActionsResult {
  const modal = usePermissionModal();
  const {
    form,
    launchConfig,
    projects,
    selectedFlowCanonical,
    repositoryAliasMapping,
    setRepositoryMappingOpen,
    canLaunch,
    modelPreflight,
  } = args;

  const navigate = useNavigate();
  const { t } = useTranslation();
  const [launching, setLaunching] = useState(false);
  const launchInFlight = useRef(false);
  const pendingLaunch = useRef<{ args: CreateRunArgs; submission: RunLaunchSubmission } | null>(null);
  const [retryAvailable, setRetryAvailable] = useState(false);

  const prepareRepositoryMapping = (
    repositoryAliasesValue: string[] | undefined,
  ): RepositoryAliasMapping | Record<string, never> | null => {
    if (!launchConfig?.multirepository) return {};
    const flowAliases = extractFlowRepositoryAliases(launchConfig?.flow);
    const mappingState = buildRepositoryMappingState({
      flowAliases,
      selectedAliases: repositoryAliasesValue || [],
      mapping: repositoryAliasMapping,
    });
    if (mappingState.launchable) {
      return mappingState.effectiveMapping;
    }
    setRepositoryMappingOpen(() => true);
    message.error(t('runLaunch.errorMapAliases'));
    return null;
  };

  const readConfirmedArgs = async (): Promise<CreateRunArgs | null> => {
    const current = (await form.validateFields()) as RunLaunchFormValues;
    const values: RunLaunchFormValues = {
      ...current,
      env: { ...form.getFieldValue('env') },
      repository_aliases: current.repository_aliases?.slice(),
      repository_branch_overrides: current.repository_branch_overrides && { ...current.repository_branch_overrides },
      external_gate_bindings: current.external_gate_bindings && { ...current.external_gate_bindings },
      user_files: current.user_files?.map((file) => (file instanceof File ? file : { ...file })),
    };
    if (!selectedFlowCanonical) {
      message.error(t('runLaunch.errorSelectFlow'));
      return null;
    }
    const aliasMapping = prepareRepositoryMapping(values.repository_aliases);
    if (aliasMapping === null) return null;
    if (!modelPreflight.ready || !modelPreflight.data) {
      message.error(t('runLaunch.errorModelsNotReady'));
      return null;
    }
    const selectedModel = values.run_model || modelPreflight.data.selected_model;
    const replacements = (modelPreflight.data.unavailable_model_nodes || []).map((replacement) => ({
      ...replacement,
      effective_model: selectedModel,
    }));
    let confirmed = replacements.length === 0;
    if (replacements.length > 0) {
      confirmed = await new Promise<boolean>((resolve) => {
        modal.confirm({
          title: t('runLaunch.replaceModelsTitle'),
          content: createElement(
            'div',
            null,
            replacements.map((item) => createElement(
              'div',
              { key: item.node_id },
              `${item.node_id}: ${item.configured_model} → ${item.effective_model}`,
            )),
          ),
          onOk: () => resolve(true),
          onCancel: () => resolve(false),
        });
      });
    }
    if (!confirmed) return null;
    return {
      values,
      selectedFlowCanonical,
      launchFlow: launchConfig?.flow || null,
      project: projects.find((item) => item.id === values.project_id),
      aliasMapping,
      confirmModelReplacements: replacements.length > 0,
      confirmedModelReplacements: replacements,
      ...(modelPreflight.data.catalog && { modelCatalogConfirmation: modelPreflight.data.catalog }),
    };
  };

  const submit = async (startNew: boolean): Promise<void> => {
    if (launchInFlight.current) return;
    launchInFlight.current = true;
    setLaunching(true);
    let intent = startNew ? null : pendingLaunch.current;
    try {
      if (!intent) {
        const requestKey = idempotencyHeader();
        if (startNew && pendingLaunch.current) {
          const confirmed = await new Promise<boolean>((resolve) => {
            modal.confirm({
              title: t('runLaunch.separateLaunchTitle'),
              content: t('runLaunch.separateLaunchBody'),
              onOk: () => resolve(true),
              onCancel: () => resolve(false),
            });
          });
          if (!confirmed) return;
        }
        const launchArgs = await readConfirmedArgs();
        if (!launchArgs) return;
        intent = { args: launchArgs, submission: { requestKey } };
      }
      const response = await createRun(intent.args, intent.submission);
      if (!response?.run_id) throw new Error(t('runLaunch.errorStartRun'));
      pendingLaunch.current = null;
      setRetryAvailable(false);
      writeLastRunId(response.run_id);
      message.success(t('runLaunch.flowStarted', { runId: response.run_id }));
      navigate(`/run-console?runId=${response.run_id}`);
    } catch (error) {
      if (isFormValidationError(error)) return;
      const code = errorCode(error);
      const stalePreflight = code === 'RUN_MODEL_UNAVAILABLE' || code === 'RUN_MODEL_CONFIRMATION_STALE';
      if (intent?.submission.body !== undefined && !stalePreflight && isSubmissionUnresolved(error)) {
        pendingLaunch.current = intent;
      } else if (pendingLaunch.current === intent) {
        pendingLaunch.current = null;
      }
      setRetryAvailable(pendingLaunch.current !== null);
      if (stalePreflight) modelPreflight.retry();
      message.errorFrom(error, t('runLaunch.errorStartRun'));
    } finally {
      launchInFlight.current = false;
      setLaunching(false);
    }
  };

  const handleLaunch = (): Promise<void> => submit(false);
  const handleNewLaunch = (): Promise<void> => submit(true);

  const handleLaunchShortcut = (
    event: {
      key: string;
      metaKey: boolean;
      ctrlKey: boolean;
      preventDefault: () => void;
    },
  ): void => {
    if (event.key !== 'Enter' || (!event.metaKey && !event.ctrlKey)) return;
    event.preventDefault();
    if ((!canLaunch && !retryAvailable) || launching) return;
    void handleLaunch();
  };

  return {
    launching,
    retryAvailable,
    handleLaunch,
    handleNewLaunch,
    handleLaunchShortcut,
  };
}

function errorCode(error: unknown): string | undefined {
  if (!error || typeof error !== 'object' || !('code' in error)) return undefined;
  const code = (error as { code?: unknown }).code;
  return typeof code === 'string' ? code : undefined;
}

function isSubmissionUnresolved(error: unknown): boolean {
  if (!(error instanceof ApiRequestError)) return true;
  return error.status >= 500 || error.status === 408 || error.status === 429
    || (error.status === 409 && error.message.endsWith('Idempotency key is already in progress'));
}
