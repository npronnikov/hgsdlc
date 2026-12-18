/**
 * useProductPipelineDerived — чистая производная state-машина live-run панели:
 * текущий узел/шаг, gate-статусы, statusText, elapsed, человеко-гейт-флаги.
 *
 * Вынесено из useProductPipeline, чтобы разрядить god-хук (05-decision §2.1/R1).
 * Selected-gate actions come from the backend and remain bound to the actor and request epoch.
 */
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { AuthUser, RoleDescriptor } from '@shared/auth/types';
import { loadInputGatePermissions, loadGateReview } from '@domains/runtime/gate';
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
  user: AuthUser | null | undefined;
  roleDescriptors?: RoleDescriptor[];
  actorSession?: string;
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
  canSubmitInput: boolean;
  canApproveGate: boolean;
  gatePermissionsError: Error | null;
  gatePermissionsLoading: boolean;
  gateDraftIdentity: string;
  reloadGatePermissions: () => void;
}

export function useProductPipelineDerived(
  input: ProductPipelineDerivedInput,
): ProductPipelineDerivedResult {
  const { t } = useTranslation();
  const { activeRun, runNodes, flowNodeTitlesById, flowNodeOrder, projects, elapsedNowMs, user, roleDescriptors, actorSession } =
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
  const hasLegacyGatePermissions = hasHumanGate && currentGate?.gate_kind !== 'ai_clarification';
  const actorId = typeof user?.id === 'string' ? user.id : user?.username || '';
  const runId = activeRun?.run_id || activeRun?.id;
  const selectedId = currentGate?.gate_id;
  const gateKind = currentGate?.gate_kind;
  const gateVersion = currentGate?.resource_version;
  const gateDraftIdentity = JSON.stringify([actorSession || '', actorId, runId, selectedId, gateKind]);
  const [permissionRevision, setPermissionRevision] = useState(0);
  const context = JSON.stringify([gateDraftIdentity, gateVersion, permissionRevision]);
  const reloadGatePermissions = useCallback(() => setPermissionRevision((value) => value + 1), []);
  const contextRef = useRef(context);
  contextRef.current = context;
  const epoch = useRef(0);
  const [read, setRead] = useState<{ context: string; draftIdentity: string; canView: boolean; canSubmit: boolean; canApprove: boolean;
    loading: boolean; error: Error | null } | null>(null);
  useEffect(() => {
    const request = ++epoch.current;
    const abort = new AbortController();
    if (!hasLegacyGatePermissions || !selectedId) { setRead(null); return; }
    setRead((previous) => ({ context, draftIdentity: gateDraftIdentity, canView: previous?.draftIdentity === gateDraftIdentity && previous.canView,
      canSubmit: false, canApprove: false, loading: true, error: null }));
    const load = async () => {
      try {
        let canView: boolean; let canSubmit = false; let canApprove = false;
        if (hasHumanInputGate) {
          const result = await loadInputGatePermissions(selectedId, abort.signal);
          if (result.gate_id !== selectedId || result.run_id !== runId
              || result.gate_kind !== 'human_input') throw new Error(t('gate.loadGateFailed'));
          canView = result.permissions?.can_view_code === true;
          canSubmit = String(result.gate_version) === String(gateVersion)
            && result.permissions?.can_submit === true;
        } else {
          const result = await loadGateReview(selectedId, abort.signal);
          if (result.gate_id !== selectedId || result.run_id !== runId) throw new Error(t('gate.loadGateFailed'));
          canView = true;
          canApprove = String(result.gate_version) === String(gateVersion)
            && result.permissions?.can_approve === true;
        }
        if (!abort.signal.aborted && request === epoch.current && contextRef.current === context) {
          setRead({ context, draftIdentity: gateDraftIdentity, canView, canSubmit, canApprove, loading: false, error: null });
        }
      } catch (error) {
        if (!abort.signal.aborted && request === epoch.current && contextRef.current === context) {
          setRead((previous) => ({ context, draftIdentity: gateDraftIdentity, canView: previous?.draftIdentity === gateDraftIdentity && previous.canView,
            canSubmit: false, canApprove: false, loading: false, error: error as Error }));
        }
      }
    };
    void load();
    return () => { ++epoch.current; abort.abort(); };
  }, [context, gateDraftIdentity, selectedId, runId, gateVersion, hasLegacyGatePermissions, hasHumanInputGate, permissionRevision, t]);
  const currentRead = read?.draftIdentity === gateDraftIdentity ? read : null;
  const currentPermissions = currentRead?.context === context && !currentRead.loading && !currentRead.error;
  const gatePayloadReady = currentGate?.event_payload_pending !== true;
  const canSubmitInput = hasHumanInputGate && gatePayloadReady && currentPermissions && currentRead.canSubmit === true;
  const canApproveGate = !hasHumanInputGate && gatePayloadReady && currentPermissions && currentRead.canApprove === true;
  const showsInlineHumanInputPanel = hasHumanInputGate && currentRead?.canView === true;
  const showsInlineGatePanel = hasLegacyGatePermissions && currentRead?.canView === true;
  const gatePermissionsError = currentRead?.context === context ? currentRead.error : null;
  const gatePermissionsLoading = hasLegacyGatePermissions && (!gatePayloadReady || (!currentPermissions && !gatePermissionsError));
  const gateRole = String(currentGate?.assignee_role || '').trim();
  const nonProductOwnerGateStatusText = hasLegacyGatePermissions && !canSubmitInput && !canApproveGate
    ? t('pipeline.waitingForGate', {
      role: roleDescriptors?.find((role) => role.id === gateRole)?.label || gateRole,
      action: t(hasHumanInputGate ? 'pipeline.gateActionInput' : 'pipeline.gateActionApproval'),
    }) : null;

  const statusText = useMemo(() => {
    if (!activeRun) {
      return t('pipeline.waitingRunStatus');
    }
    if (activeRun.status === 'running') {
      return t('pipeline.runningStep', { step: runningStepInfo.step, total: runningStepInfo.total });
    }
    if (activeRun.queued_gate_id) return t('clarification.queued');
    if (currentGate?.gate_kind === 'ai_clarification') return t('clarification.opened');
    if (nonProductOwnerGateStatusText) {
      return nonProductOwnerGateStatusText;
    }
    const publishSuffix = activeRun?.publish_status
      ? t('pipeline.publishStatusSuffix', { status: formatRunStatusLabel(activeRun.publish_status) })
      : '';
    return `${formatRunStatusLabel(activeRun.status)}${publishSuffix}`;
  }, [activeRun, currentGate?.gate_kind, nonProductOwnerGateStatusText, runningStepInfo.step, runningStepInfo.total, t]);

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
    canSubmitInput,
    canApproveGate,
    gatePermissionsError,
    gatePermissionsLoading,
    gateDraftIdentity,
    reloadGatePermissions,
  };
}
