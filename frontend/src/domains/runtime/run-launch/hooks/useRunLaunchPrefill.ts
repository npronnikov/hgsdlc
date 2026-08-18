/**
 * useRunLaunchPrefill — префилл формы RunLaunch из существующего прогона
 * (роут /run-launch?retryRunId={runId}, кнопка «Повторить запуск»).
 *
 * Машина фаз: idle → pending (параметры загружены, ждём projects/flows) →
 * flow-selected (выбран project/flow, ждём launchConfig) → applied.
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
import { message } from '@shared/index';
import { repositoryAliases, type PipelineFlow, type PipelineProject } from '@domains/project/pipeline';
import { fetchRunLaunchParams } from '../api';
import type { LaunchConfig, OutboundHook, RunLaunchParams } from '../model';

type PrefillPhase = 'idle' | 'pending' | 'flow-selected' | 'applied' | 'failed';

export interface UseRunLaunchPrefillArgs {
  form: FormInstance;
  projects: PipelineProject[];
  flows: PipelineFlow[];
  outboundHooks: OutboundHook[];
  launchConfig: LaunchConfig;
  selectedFlowId: string | null;
  handleProjectChange: (value: string) => void;
  handleFlowChange: (value: string) => void;
  handleRepositoryAliasesChange: (aliases: string[]) => void;
}

export function useRunLaunchPrefill(args: UseRunLaunchPrefillArgs): void {
  const {
    form,
    projects,
    flows,
    outboundHooks,
    launchConfig,
    selectedFlowId,
    handleProjectChange,
    handleFlowChange,
    handleRepositoryAliasesChange,
  } = args;

  const [searchParams] = useSearchParams();
  const { t } = useTranslation();
  const retryRunId = searchParams.get('retryRunId');
  const [phase, setPhase] = useState<PrefillPhase>('idle');
  const [params, setParams] = useState<RunLaunchParams | null>(null);
  const appliedRunIdRef = useRef<string | null>(null);

  const applyFormValues = (prefill: RunLaunchParams, flowSelected: boolean): void => {
    form.setFieldsValue({
      feature_request: prefill.feature_request,
      ...(prefill.ai_session_mode ? { ai_session_mode: prefill.ai_session_mode } : {}),
      ...(prefill.publish_mode ? { publish_mode: prefill.publish_mode } : {}),
      ...(prefill.gate_mode ? { gate_mode: prefill.gate_mode } : {}),
    });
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
        if (prefill.flow_repository_alias && selectedAliases.includes(prefill.flow_repository_alias)) {
          form.setFieldValue('flow_repository_alias', prefill.flow_repository_alias);
        }
        const overrides = Object.fromEntries(
          Object.entries(prefill.repository_branch_overrides || {})
            .filter(([alias]) => selectedAliases.includes(alias)),
        );
        form.setFieldValue('repository_branch_overrides', overrides);
      }
    }

    const knownHookIds = new Set((outboundHooks || []).map((hook) => hook.id));
    form.setFieldValue(
      'outbound_hooks',
      (prefill.outbound_hooks || []).filter((hookId) => knownHookIds.has(hookId)),
    );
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

  // ───────── pending → flow-selected: выбор project/flow после загрузки списков ─────────
  useEffect(() => {
    if (phase !== 'pending' || !params || projects.length === 0) {
      return;
    }
    if (projects.some((item) => item.id === params.project_id)) {
      handleProjectChange(params.project_id);
    } else {
      message.warning(t('runLaunch.prefillProjectUnavailable'));
    }
    const flow = flows.find((item) => item.canonical_name === params.flow_canonical_name)
      || flows.find((item) => item.flow_id === params.flow_id);
    if (flow) {
      handleFlowChange(flow.flow_id);
      setPhase('flow-selected');
    } else {
      message.warning(t('runLaunch.prefillFlowUnavailable', { flow: params.flow_canonical_name }));
      applyFormValues(params, false);
      setPhase('applied');
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [phase, params, projects, flows]);

  // ───────── flow-selected → applied: значения после готовности launchConfig ─────────
  // (к этому моменту flow-эффект формы уже сбросил env/aliases — применение идёт поверх)
  useEffect(() => {
    if (phase !== 'flow-selected' || !params) {
      return;
    }
    if (!launchConfig.flow || launchConfig.flow.flow_id !== selectedFlowId) {
      return;
    }
    if (appliedRunIdRef.current === params.run_id) {
      return;
    }
    appliedRunIdRef.current = params.run_id;
    applyFormValues(params, true);
    setPhase('applied');
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [phase, params, launchConfig.flow, selectedFlowId]);
}
