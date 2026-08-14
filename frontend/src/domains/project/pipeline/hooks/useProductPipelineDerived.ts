/**
 * useProductPipelineDerived — чистая производная state-машина live-run панели:
 * текущий узел/шаг, gate-статусы, statusText, elapsed, человеко-гейт-флаги.
 *
 * Вынесено из useProductPipeline, чтобы разрядить god-хук (05-decision §2.1/R1).
 * Чистые мемо от входных данных — без эффектов и таймеров; поведение 1:1 с исходником.
 */
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { isPlatformOperator } from '@shared/index';
import type { RoleHaver } from '@shared/rbac/roleModel';
import type { PipelineProject, RunNode, RunRecord } from '../api';
import {
  HUMAN_GATE_KINDS,
  buildFlowNodeMetaFromNodes,
  formatElapsedDuration,
  formatRunStatusLabel,
} from './productPipelineHelpers';

export interface ProductPipelineDerivedInput {
  activeRun: RunRecord | null;
  runNodes: RunNode[];
  flowNodeTitlesById: Record<string, string>;
  flowNodeOrder: string[];
  projects: PipelineProject[];
  elapsedNowMs: number;
  user: RoleHaver;
}

export interface ProductPipelineDerivedResult {
  isFlowFinished: boolean;
  currentNodeId: string | null;
  currentNodeTitle: string | null;
  currentProjectName: string | null;
  elapsedRunTimeLabel: string | null;
  runningStepInfo: { step: number; total: number };
  currentGate: RunRecord['current_gate'];
  hasHumanGate: boolean;
  showsInlineHumanInputPanel: boolean;
  showsInlineGatePanel: boolean;
  nonProductOwnerGateStatusText: string | null;
  statusText: string;
}

export function useProductPipelineDerived(
  input: ProductPipelineDerivedInput,
): ProductPipelineDerivedResult {
  const { t } = useTranslation();
  const { activeRun, runNodes, flowNodeTitlesById, flowNodeOrder, projects, elapsedNowMs, user } =
    input;

  const isFlowFinished = useMemo(
    () =>
      ['completed', 'failed', 'publish_failed', 'crashed'].includes(
        String(activeRun?.status || '').toLowerCase(),
      ),
    [activeRun?.status],
  );

  const currentNodeId = useMemo(() => {
    if (activeRun?.current_node_id) {
      return activeRun.current_node_id;
    }
    const runningNode = runNodes.find((item) => item.status === 'running');
    if (runningNode?.node_id) {
      return runningNode.node_id;
    }
    return runNodes[runNodes.length - 1]?.node_id || null;
  }, [activeRun?.current_node_id, runNodes]);

  const snapshotFlowNodeMeta = useMemo(
    () => buildFlowNodeMetaFromNodes(activeRun?.flow_snapshot?.nodes),
    [activeRun?.flow_snapshot?.nodes],
  );

  const effectiveFlowNodeTitlesById = useMemo(
    () =>
      Object.keys(flowNodeTitlesById).length > 0
        ? flowNodeTitlesById
        : snapshotFlowNodeMeta.titleById,
    [flowNodeTitlesById, snapshotFlowNodeMeta.titleById],
  );

  const effectiveFlowNodeOrder = useMemo(
    () => (flowNodeOrder.length > 0 ? flowNodeOrder : snapshotFlowNodeMeta.nodeOrder),
    [flowNodeOrder, snapshotFlowNodeMeta.nodeOrder],
  );

  const currentNodeTitle = useMemo(() => {
    if (!currentNodeId) {
      return null;
    }
    const direct = effectiveFlowNodeTitlesById[currentNodeId];
    if (direct) {
      return direct;
    }
    const currentExecution = runNodes.find((item) => item.node_id === currentNodeId);
    return currentExecution?.node_title || currentExecution?.title || currentNodeId;
  }, [currentNodeId, effectiveFlowNodeTitlesById, runNodes]);

  const currentProjectName = useMemo(() => {
    if (!activeRun?.project_id) {
      return null;
    }
    const project = projects.find((item) => item.id === activeRun.project_id);
    return project?.name || activeRun.project_id;
  }, [activeRun?.project_id, projects]);

  const runStartTimestamp = activeRun?.started_at || activeRun?.created_at || null;
  const elapsedRunTimeLabel = useMemo(() => {
    if (!runStartTimestamp) {
      return null;
    }
    const startMs = new Date(runStartTimestamp).getTime();
    if (Number.isNaN(startMs)) {
      return null;
    }
    return formatElapsedDuration((elapsedNowMs - startMs) / 1000);
  }, [elapsedNowMs, runStartTimestamp]);

  const runningStepInfo = useMemo(() => {
    const uniqueExecutedNodes = Array.from(
      new Set(runNodes.map((node) => node?.node_id).filter(Boolean) as string[]),
    );
    const totalSteps = Math.max(effectiveFlowNodeOrder.length, uniqueExecutedNodes.length, 1);
    if (!currentNodeId) {
      return { step: 1, total: totalSteps };
    }
    const flowIndex = effectiveFlowNodeOrder.indexOf(currentNodeId);
    if (flowIndex >= 0) {
      return { step: flowIndex + 1, total: totalSteps };
    }
    const executedIndex = uniqueExecutedNodes.indexOf(currentNodeId);
    if (executedIndex >= 0) {
      return { step: executedIndex + 1, total: totalSteps };
    }
    return { step: 1, total: totalSteps };
  }, [currentNodeId, effectiveFlowNodeOrder, runNodes]);

  const currentGate = activeRun?.current_gate || null;
  const hasHumanGate = Boolean(currentGate && HUMAN_GATE_KINDS.includes(currentGate.gate_kind || ''));

  const hasHumanInputGate = hasHumanGate && currentGate?.gate_kind === 'human_input';
  const currentGateAssigneeRole = String(currentGate?.assignee_role || 'TEAM_MEMBER');
  const userRoles = Array.isArray(user?.roles) ? (user?.roles as string[]) : [];
  const gateAssigneeRoleRaw = String(currentGate?.assignee_role || '').trim();
  const canActOnCurrentGate =
    hasHumanGate &&
    (Boolean(isPlatformOperator(user)) || !gateAssigneeRoleRaw || userRoles.includes(gateAssigneeRoleRaw));
  const showsInlineHumanInputPanel = hasHumanInputGate && canActOnCurrentGate;
  const showsInlineGatePanel = hasHumanGate && canActOnCurrentGate;
  const nonProductOwnerGateStatusText =
    hasHumanGate && !canActOnCurrentGate
      ? t('pipeline.waitingForGate', {
          role:
            currentGateAssigneeRole === 'TEAM_MEMBER'
              ? t('pipeline.roleTeamMember')
              : currentGateAssigneeRole,
          action:
            currentGate?.gate_kind === 'human_input'
              ? t('pipeline.gateActionInput')
              : t('pipeline.gateActionApproval'),
        })
      : null;

  const statusText = useMemo(() => {
    if (!activeRun) {
      return t('pipeline.waitingRunStatus');
    }
    if (activeRun.status === 'running') {
      return t('pipeline.runningStep', { step: runningStepInfo.step, total: runningStepInfo.total });
    }
    if (nonProductOwnerGateStatusText) {
      return nonProductOwnerGateStatusText;
    }
    const publishSuffix = activeRun?.publish_status
      ? t('pipeline.publishStatusSuffix', { status: formatRunStatusLabel(activeRun.publish_status) })
      : '';
    return `${formatRunStatusLabel(activeRun.status)}${publishSuffix}`;
  }, [activeRun, nonProductOwnerGateStatusText, runningStepInfo.step, runningStepInfo.total, t]);

  return {
    isFlowFinished,
    currentNodeId,
    currentNodeTitle,
    currentProjectName,
    elapsedRunTimeLabel,
    runningStepInfo,
    currentGate,
    hasHumanGate,
    showsInlineHumanInputPanel,
    showsInlineGatePanel,
    nonProductOwnerGateStatusText,
    statusText,
  };
}
