/**
 * useRunLaunchPrefill — префилл формы RunLaunch из существующего прогона
 * (роут /run-launch?retryRunId={runId}, кнопка «Повторить запуск»).
 *
 * Машина фаз: idle → pending (параметры загружены, ждём projects/flows) →
 * flow-selected (выбран project/flow, ждём launchConfig) | pending-project
 * (flow недоступен, ждём переключения project) → applied.
 *
 * Хук вызывается ПОСЛЕДНИМ в теле useRunLaunchForm: эффекты сиблинг-хуков
 * выполняются в порядке вызова, поэтому применение префилла всегда происходит
 * после сбрасывающих эффектов формы (сброс repository_aliases при смене project,
 * env={} при загрузке flow) в том же коммите — значения «прилипают».
 */

import { useEffect, useRef, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import type { FormInstance } from 'antd';
import { message, type PublishModeOption } from '@shared/index';
import { repositoryAliases, type PipelineFlow, type PipelineProject } from '@domains/project/pipeline';
import { fetchRunLaunchParams } from '../api';
import type {
  LaunchConfig,
  OutboundHook,
  RepositoryAliasMapping,
  RunLaunchParams,
} from '../model';

type PrefillPhase =
  | 'idle'
  | 'pending'
  | 'flow-selected'
  | 'pending-project'
  | 'applied'
  | 'failed';

export interface UseRunLaunchPrefillArgs {
  form: FormInstance;
  projects: PipelineProject[];
  flows: PipelineFlow[];
  outboundHooks: OutboundHook[];
  launchConfig: LaunchConfig;
  selectedFlowId: string | null;
  projectIdValue: string | null | undefined;
  publishModeOptions: PublishModeOption[];
  handleProjectChange: (value: string) => void;
  handleFlowChange: (value: string) => void;
  handleRepositoryAliasesChange: (aliases: string[]) => void;
  setBranchOverridesOpen: (updater: (value: boolean) => boolean) => void;
  setRepositoryAliasMapping: (mapping: RepositoryAliasMapping) => void;
}

export function useRunLaunchPrefill(args: UseRunLaunchPrefillArgs): void {
  const {
    form,
    projects,
    flows,
    outboundHooks,
    launchConfig,
    selectedFlowId,
    projectIdValue,
    publishModeOptions,
    handleProjectChange,
    handleFlowChange,
    handleRepositoryAliasesChange,
    setBranchOverridesOpen,
    setRepositoryAliasMapping,
  } = args;

  const [searchParams] = useSearchParams();
  const { t } = useTranslation();
  const retryRunId = searchParams.get('retryRunId');
  const [phase, setPhase] = useState<PrefillPhase>('idle');
  const [params, setParams] = useState<RunLaunchParams | null>(null);
  const appliedRunIdRef = useRef<string | null>(null);
  const prefillFlowIdRef = useRef<string | null>(null);

  const applyFormValues = (prefill: RunLaunchParams, flowSelected: boolean): void => {
    form.setFieldsValue({
      feature_request: prefill.feature_request,
      // Приложенные файлы исходника — только имена-подсказка: File-объекты
      // восстановить нельзя, пользователь выбирает файлы заново (§8)
      prev_user_files: prefill.user_files || [],
      ...(prefill.ai_session_mode ? { ai_session_mode: prefill.ai_session_mode } : {}),
      ...(prefill.publish_mode ? { publish_mode: prefill.publish_mode } : {}),
      ...(prefill.gate_mode ? { gate_mode: prefill.gate_mode } : {}),
      // null = в исходном прогоне модель не выбирали — префил не затирает
      // авто-дефолт из model-preflight
      ...(prefill.run_model ? { run_model: prefill.run_model } : {}),
    });
    if (prefill.publish_mode && (publishModeOptions || []).length > 0) {
      const option = publishModeOptions.find((item) => item.value === prefill.publish_mode);
      if (!option || option.enabled === false) {
        message.warning(t('runLaunch.prefillPublishModeUnavailable', { mode: prefill.publish_mode }));
      }
    }
    if (prefill.pr_commit_strategy) {
      form.setFieldValue('pr_commit_strategy', prefill.pr_commit_strategy);
    }
    // Лишние env-ключи безвредны: бэкенд требует только required ⊆ provided
    const env = Object.fromEntries(
      Object.entries(prefill.env || {}).map(([key, value]) => [key, value == null ? '' : String(value)]),
    );
    form.setFieldValue('env', env);

    if (flowSelected) {
      const currentProject = projects.find((item) => item.id === form.getFieldValue('project_id')) || null;
      const currentAliases = new Set(repositoryAliases(currentProject).map(String));
      const selectedAliases = (prefill.repository_aliases || []).filter((alias) => currentAliases.has(alias));
      if (selectedAliases.length > 0) {
        handleRepositoryAliasesChange(selectedAliases);
        form.setFieldValue('repository_aliases', selectedAliases);
        if (prefill.flow_repository_alias && selectedAliases.includes(prefill.flow_repository_alias)) {
          form.setFieldValue('flow_repository_alias', prefill.flow_repository_alias);
        }
        const overrides = Object.fromEntries(
          Object.entries(prefill.repository_branch_overrides || {})
            .filter(([alias]) => selectedAliases.includes(alias)),
        );
        form.setFieldValue('repository_branch_overrides', overrides);
        if (Object.keys(overrides).length > 0) {
          // Form.Item-ы оверрайдов монтируются только при открытой панели — иначе
          // validateFields() молча выкидывает поле из payload
          setBranchOverridesOpen(() => true);
        }
        if (prefill.repository_alias_mapping && Object.keys(prefill.repository_alias_mapping).length > 0) {
          setRepositoryAliasMapping(prefill.repository_alias_mapping);
        }
      }
      if (
        launchConfig.multirepository === false &&
        !prefill.flow_repository_alias &&
        selectedAliases.length > 1
      ) {
        message.warning(t('runLaunch.prefillFlowRepoUnresolved'));
      }
    }

    const knownHookIds = new Set((outboundHooks || []).map((hook) => hook.id));
    const savedHookIds = prefill.outbound_hooks || [];
    const keptHookIds = savedHookIds.filter((hookId) => knownHookIds.has(hookId));
    if (keptHookIds.length < savedHookIds.length) {
      message.warning(t('runLaunch.prefillHooksUnavailable'));
    }
    form.setFieldValue('outbound_hooks', keptHookIds);
    message.info(t('runLaunch.prefillApplied', { runId: prefill.run_id }));
  };

  // ───────── idle → pending: загрузка параметров исходного прогона ─────────
  useEffect(() => {
    if (!retryRunId || phase !== 'idle') {
      return;
    }
    let cancelled = false;
    setPhase('pending');
    fetchRunLaunchParams(retryRunId)
      .then((result) => {
        if (!cancelled) {
          setParams(result);
        }
      })
      .catch((err) => {
        if (cancelled) {
          return;
        }
        setPhase('failed');
        message.errorFrom(err, t('runLaunch.prefillFailed'));
      });
    return () => {
      cancelled = true;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [retryRunId]);

  // ───────── pending → flow-selected | pending-project: выбор project/flow ─────────
  useEffect(() => {
    if (phase !== 'pending' || !params || projects.length === 0) {
      return;
    }
    if (!projects.some((item) => item.id === params.project_id)) {
      // Проект исходника недоступен: flow/env исходника нельзя прививать к дефолтному
      // проекту — только flow-независимые поля, без выбора flow
      message.warning(t('runLaunch.prefillProjectUnavailable'));
      applyFormValues(params, false);
      setPhase('applied');
      return;
    }
    handleProjectChange(params.project_id);
    const flow = flows.find((item) => item.canonical_name === params.flow_canonical_name)
      || flows.find((item) => item.flow_id === params.flow_id);
    if (flow) {
      prefillFlowIdRef.current = flow.flow_id;
      handleFlowChange(flow.flow_id);
      setPhase('flow-selected');
    } else {
      message.warning(t('runLaunch.prefillFlowUnavailable', { flow: params.flow_canonical_name }));
      // Применяем после переключения project: иначе flow-эффект формы следующим
      // коммитом затрёт env={}
      setPhase('pending-project');
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [phase, params, projects, flows]);

  // ───────── pending-project → applied: env «прилипает» после смены project ─────────
  useEffect(() => {
    if (phase !== 'pending-project' || !params) {
      return;
    }
    if (projectIdValue !== params.project_id) {
      return;
    }
    if (appliedRunIdRef.current === params.run_id) {
      return;
    }
    appliedRunIdRef.current = params.run_id;
    applyFormValues(params, false);
    setPhase('applied');
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [phase, params, projectIdValue]);

  // ───────── flow-selected → applied: значения после готовности launchConfig ─────────
  // (к этому моменту flow-эффект формы уже сбросил env/aliases — применение идёт поверх)
  useEffect(() => {
    if (phase !== 'flow-selected' || !params) {
      return;
    }
    const prefillFlowId = prefillFlowIdRef.current;
    if (selectedFlowId && selectedFlowId !== prefillFlowId) {
      // Пользователь успел сменить flow — гасим префилл молча (null = выбор
      // префилла ещё не доехал до пропа, ждём)
      setPhase('applied');
      return;
    }
    if (appliedRunIdRef.current === params.run_id) {
      return;
    }
    if (launchConfig.error) {
      // fetchFlowDetails упал (generic-ошибка уже показана формой) — применяем
      // flow-независимые поля
      appliedRunIdRef.current = params.run_id;
      applyFormValues(params, false);
      setPhase('applied');
      return;
    }
    if (!launchConfig.flow || launchConfig.flow.flow_id !== prefillFlowId) {
      return;
    }
    appliedRunIdRef.current = params.run_id;
    applyFormValues(params, true);
    setPhase('applied');
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [phase, params, launchConfig, selectedFlowId]);
}
