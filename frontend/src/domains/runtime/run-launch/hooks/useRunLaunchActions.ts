/**
 * useRunLaunchActions — submit прогона + Idempotency-Key + error handling.
 *
 * Срез из god-хука useRunLaunch: handleLaunch (validateFields → createRun →
 * writeLastRunId → navigate) и handleLaunchShortcut (Cmd/Ctrl+Enter).
 *
 * Машиная граница ui→api: хук ходит только через api/runLaunchApi.createRun,
 * которая внутри себя использует idempotencyHeader() из @shared/api/idempotency.
 */

import { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { type FormInstance } from 'antd';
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
} from '../model';

export interface UseRunLaunchActionsArgs {
  form: FormInstance;
  launchConfig: LaunchConfig;
  projects: PipelineProject[];
  selectedFlowCanonical: string | null;
  repositoryAliasMapping: RepositoryAliasMapping;
  setRepositoryMappingOpen: (updater: (value: boolean) => boolean) => void;
  canLaunch: boolean;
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
  } = args;

  const navigate = useNavigate();
  const { t } = useTranslation();
  const [launching, setLaunching] = useState(false);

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
      };
      if (!selectedFlowCanonical) {
        message.error(t('runLaunch.errorSelectFlow'));
        return;
      }
      const aliasMapping = prepareRepositoryMapping(values.repository_aliases);
      if (aliasMapping === null) return;
      setLaunching(true);
      const response = await createRun({
        values,
        selectedFlowCanonical,
        launchFlow: launchConfig?.flow || null,
        project: projects.find((item) => item.id === values.project_id),
        aliasMapping,
      });
      writeLastRunId(response.run_id);
      message.success(t('runLaunch.flowStarted', { runId: response.run_id }));
      navigate(`/run-console?runId=${response.run_id}`);
    } catch (err) {
      if (isFormValidationError(err)) return;
      message.errorFrom(err, t('runLaunch.errorStartRun'));
    } finally {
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
