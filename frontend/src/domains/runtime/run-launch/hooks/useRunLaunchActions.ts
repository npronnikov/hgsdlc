/**
 * useRunLaunchActions — submit прогона + Idempotency-Key + error handling.
 *
 * Срез из god-хука useRunLaunch: handleLaunch (validateFields → createRun →
 * writeLastRunId → navigate) и handleLaunchShortcut (Cmd/Ctrl+Enter).
 *
 * Машиная граница ui→api: хук ходит только через api/runLaunchApi.createRun,
 * которая внутри себя использует idempotencyHeader() из @shared/api/idempotency.
 */

import { createElement, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { Modal, type FormInstance } from 'antd';
import { message, isFormValidationError, writeLastRunId } from '@shared/index';
import type { PipelineProject } from '@domains/project/pipeline';
import {
  buildRepositoryMappingState,
  extractFlowRepositoryAliases,
} from '@domains/flow-editor/lib';
import { createRun } from '../api';
import type {
  LaunchConfig,
  RepositoryAliasMapping,
  RunModelPreflightResponse,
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

  const handleLaunch = async (): Promise<void> => {
    if (launchInFlight.current) return;
    launchInFlight.current = true;
    setLaunching(true);
    try {
      // validateFields возвращает значения формы; типизируем как Record<string, unknown>.
      const values = (await form.validateFields()) as {
        project_id?: string;
        repository_aliases?: string[];
        flow_repository_alias?: string;
        repository_branch_overrides?: Record<string, string>;
        feature_request?: string;
        publish_mode?: string;
        gate_mode?: string;
        ai_session_mode?: string;
        work_branch?: string;
        pr_commit_strategy?: string;
        outbound_hooks?: string[];
        env?: Record<string, string>;
        run_model?: string;
      };
      if (!selectedFlowCanonical) {
        message.error(t('runLaunch.errorSelectFlow'));
        return;
      }
      const aliasMapping = prepareRepositoryMapping(values.repository_aliases);
      if (aliasMapping === null) return;
      if (!modelPreflight.ready || !modelPreflight.data) {
        message.error('Wait until coding agent models are loaded');
        return;
      }
      const selectedModel = values.run_model || modelPreflight.data.selected_model;
      const replacements = (modelPreflight.data.unavailable_model_nodes || []).map((replacement) => ({
        ...replacement,
        effective_model: selectedModel,
      }));
      let confirmed = replacements.length === 0;
      if (replacements.length > 0) {
        confirmed = await new Promise<boolean>((resolve) => {
          Modal.confirm({
            title: 'Replace unavailable AI node models?',
            content: createElement(
              'div',
              null,
              replacements.map((item) => createElement(
                'div',
                { key: item.node_id },
                `${item.node_id}: ${item.configured_model} → ${item.effective_model}`,
              )),
            ),
            okText: 'Replace and launch',
            cancelText: 'Cancel',
            onOk: () => resolve(true),
            onCancel: () => resolve(false),
          });
        });
      }
      if (!confirmed) return;
      const response = await createRun({
        values,
        selectedFlowCanonical,
        launchFlow: launchConfig?.flow || null,
        project: projects.find((item) => item.id === values.project_id),
        aliasMapping,
        confirmModelReplacements: replacements.length > 0,
        confirmedModelReplacements: replacements,
      });
      writeLastRunId(response.run_id);
      message.success(t('runLaunch.flowStarted', { runId: response.run_id }));
      navigate(`/run-console?runId=${response.run_id}`);
    } catch (err) {
      if (isFormValidationError(err)) return;
      const code = errorCode(err);
      if (code === 'RUN_MODEL_UNAVAILABLE' || code === 'RUN_MODEL_CONFIRMATION_STALE') {
        modelPreflight.retry();
      }
      message.errorFrom(err, t('runLaunch.errorStartRun'));
    } finally {
      launchInFlight.current = false;
      setLaunching(false);
    }
  };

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
    if (!canLaunch || launching) return;
    void handleLaunch();
  };

  return {
    launching,
    handleLaunch,
    handleLaunchShortcut,
  };
}

function errorCode(error: unknown): string | undefined {
  if (!error || typeof error !== 'object' || !('code' in error)) return undefined;
  const code = (error as { code?: unknown }).code;
  return typeof code === 'string' ? code : undefined;
}
