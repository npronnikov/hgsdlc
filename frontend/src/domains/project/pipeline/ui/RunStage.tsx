/**
 * RunStage — state-less блок live run panel (центральная зона во время прогона).
 * Порт дословный render-блоков `renderLiveRunPanel` / `renderStageSkeleton`
 * и компонентов `ProductOwnerInputGatePanel` / `ProductOwnerApprovalGatePanel`
 * из pages/ProductPipelineMvp.jsx.
 *
 * Замыкает в себе gate-submit logic (input/approval) — но state только локальный
 * на submit (loading), безусловно вызывает callbacks из useProductPipeline.
 */

import { useRef, useState } from 'react';
import { Alert, Button, Input, Space, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { useRunAssistant } from '@domains/assistant';
import { GateClarificationPanel } from '@domains/runtime/gate';
import {
  HumanFormViewer,
  isHumanForm,
  validateHumanForm,
  message,
  idempotencyHeader,
  RouterButton,
} from '@shared/index';
import { getGateDetailPath } from '@shared/lib/runRoutes';
import {
  useGateActions,
  type RunRecord,
  type GateSubmitInputArtifact,
} from '../hooks';

const { Title, Text } = Typography;

const STAGE_MESSAGE_KEY_COUNT = 10;

interface ArtifactPayload {
  artifact_key: string;
  path: string;
  scope?: string;
  content?: string;
}

interface GatePayload {
  user_instructions?: string;
  human_input_artifacts?: ArtifactPayload[];
}

export interface CurrentGate {
  gate_id?: string;
  gate_kind?: string;
  resource_version?: number;
  payload?: GatePayload;
}

export interface RunStageProps {
  activeRunId: string | null;
  activeRun: RunRecord | null;
  currentNodeTitle: string | null;
  currentProjectName: string | null;
  statusText: string;
  elapsedRunTimeLabel: string | null;
  hasHumanGate: boolean;
  showsInlineHumanInputPanel: boolean;
  showsInlineGatePanel: boolean;
  canSubmitInput?: boolean;
  canApproveGate?: boolean;
  gatePermissionsError?: Error | null;
  gatePermissionsLoading?: boolean;
  gateDraftIdentity?: string;
  onReloadGatePermissions?: () => void;
  currentGate: CurrentGate | null | undefined;
  progressMessageIndex: number;
  isFlowFinished: boolean;
  onGateDone: () => void;
}

export function RunStage(props: RunStageProps): JSX.Element {
  const { t } = useTranslation();
  const {
    activeRunId,
    activeRun,
    currentNodeTitle,
    currentProjectName,
    statusText,
    elapsedRunTimeLabel,
    hasHumanGate,
    showsInlineHumanInputPanel,
    showsInlineGatePanel,
    currentGate,
    canSubmitInput,
    canApproveGate,
    gatePermissionsError,
    gatePermissionsLoading,
    gateDraftIdentity,
    onReloadGatePermissions,
    progressMessageIndex,
    isFlowFinished,
    onGateDone,
  } = props;
  const gateActions = useGateActions();
  const clarificationGateId = currentGate?.gate_kind === 'ai_clarification'
    ? currentGate.gate_id : activeRun?.queued_gate_id;
  useRunAssistant(activeRunId, Boolean(activeRun), showsInlineGatePanel && hasHumanGate
    && !gatePermissionsLoading && !gatePermissionsError ? currentGate?.gate_id ?? null : null);
  const panelIdentity = gateDraftIdentity || JSON.stringify([activeRunId, currentGate?.gate_id, currentGate?.gate_kind]);
  const retainedPanel = useRef({ identity: panelIdentity, granted: false });
  if (retainedPanel.current.identity !== panelIdentity) {
    retainedPanel.current = { identity: panelIdentity, granted: false };
  }
  if (showsInlineGatePanel) retainedPanel.current.granted = true;

  const stageMessages: string[] = [];
  for (let i = 0; i < STAGE_MESSAGE_KEY_COUNT; i += 1) {
    stageMessages.push(t(`pipeline.stageMsg${i}`));
  }

  if (!activeRunId) {
    return renderStageSkeleton(t('pipeline.spinningUp'), t('pipeline.submittingRunRequest'), t);
  }

  const rotatingProgressMessage = isFlowFinished
    ? t('pipeline.flowCompleted')
    : stageMessages[progressMessageIndex % stageMessages.length];

  return (
    <div className={`vp-center-panel vp-live-run-panel ${showsInlineHumanInputPanel || clarificationGateId ? 'is-human-input' : ''}`}>
      <Text className="vp-stage-kicker">{t('pipeline.pipelineStatus')}</Text>
      <Title level={3} className="vp-stage-title">
        {currentNodeTitle || t('pipeline.spinningUp')}
      </Title>
      <Text className="vp-stage-live-text">{statusText}</Text>
      <Text className="vp-live-run-meta mono">
        {currentProjectName ? `${currentProjectName} · ` : ''}
        {t('pipeline.runMeta', { id: activeRunId.slice(0, 12) })}
        {elapsedRunTimeLabel ? ` · ${elapsedRunTimeLabel}` : ''}
      </Text>

      {!hasHumanGate && !clarificationGateId && (
        <div className="vp-live-message-strip">
          <Text key={isFlowFinished ? 'flow-finished' : progressMessageIndex} className="vp-live-message-text">
            {rotatingProgressMessage}
          </Text>
        </div>
      )}
      {clarificationGateId && (
        <div className="vp-inline-gate-panel">
          <GateClarificationPanel runId={activeRunId} gateId={clarificationGateId} onAnswered={onGateDone} />
        </div>
      )}

      {hasHumanGate && gatePermissionsError && <Alert type="error" message={t('gate.loadGateFailed')}
        description={gatePermissionsError.message}
        action={<Button onClick={onReloadGatePermissions}>{t('common.refresh')}</Button>} />}
      {currentGate?.gate_kind === 'human_approval' && currentGate.gate_id && showsInlineGatePanel && !gatePermissionsLoading && !gatePermissionsError && (
        <div className="vp-inline-gate-actions">
          <RouterButton to={getGateDetailPath({ run_id: activeRunId, gate_id: currentGate.gate_id,
            gate_kind: 'human_approval' }, 'product-pipeline')}>{t('pipeline.openReview')}</RouterButton>
        </div>
      )}
      {hasHumanGate && retainedPanel.current.granted && <div
        style={{ display: showsInlineGatePanel ? 'contents' : 'none' }} aria-hidden={!showsInlineGatePanel || undefined}>
        {currentGate?.gate_kind === 'human_input' && (
          <ProductOwnerInputGatePanel key={panelIdentity} permitted={showsInlineGatePanel && canSubmitInput === true && !gatePermissionsLoading && !gatePermissionsError} gate={currentGate} onDone={onGateDone} onSubmitInput={gateActions.submitInput} />
        )}
        {currentGate?.gate_kind === 'human_approval' && (
          <ProductOwnerApprovalGatePanel key={panelIdentity} permitted={showsInlineGatePanel && canApproveGate === true && !gatePermissionsLoading && !gatePermissionsError}
            canReplay={showsInlineGatePanel && !gatePermissionsLoading && !gatePermissionsError}
            gate={currentGate} onDone={onGateDone} onApprove={gateActions.approve} />
        )}
      </div>}
    </div>
  );
}

function renderStageSkeleton(title: string, dynamicText: string, t: (key: string) => string): JSX.Element {
  return (
    <div className="vp-center-panel vp-center-panel-skeleton">
      <Text className="vp-stage-kicker">{t('pipeline.pipelineStatus')}</Text>
      <Title level={3} className="vp-stage-title">
        {title}
      </Title>
      <div className="vp-skeleton-stack" aria-hidden="true">
        <span className="vp-skeleton-line vp-skeleton-line-lg" />
        <span className="vp-skeleton-line" />
        <span className="vp-skeleton-line vp-skeleton-line-sm" />
      </div>
      <Text key={dynamicText} className="vp-stage-live-text">
        {dynamicText}
      </Text>
    </div>
  );
}

function ProductOwnerInputGatePanel({
  permitted,
  gate,
  onDone,
  onSubmitInput,
}: {
  gate: CurrentGate;
  permitted: boolean;
  onDone: () => void;
  onSubmitInput: (
    gateId: string,
    payload: {
      expected_gate_version: number;
      artifacts: GateSubmitInputArtifact[];
      comment: string;
    },
  ) => Promise<void>;
}): JSX.Element {
  const { t } = useTranslation();
  const artifacts = gate?.payload?.human_input_artifacts || [];
  const [currentIndex, setCurrentIndex] = useState(0);
  const [editedByPath, setEditedByPath] = useState<Record<string, string>>({});
  const [formsByPath, setFormsByPath] = useState<Record<string, unknown>>({});
  const [submitting, setSubmitting] = useState(false);

  const currentArtifact = artifacts[currentIndex] || null;
  const currentPath = currentArtifact?.path || '';
  const originalContent = currentArtifact?.content || '';
  const currentValue =
    editedByPath[currentPath] !== undefined ? editedByPath[currentPath] : originalContent;
  const parsedForm = isHumanForm(currentValue);

  const allEdited =
    artifacts.length === 0 || artifacts.every((a) => editedByPath[a.path] !== undefined);
  const formValidationError = (() => {
    for (const a of artifacts) {
      const val = editedByPath[a.path] !== undefined ? editedByPath[a.path] : a.content || '';
      const f = formsByPath[a.path] || isHumanForm(val);
      if (f) {
        const err = validateHumanForm(f);
        if (err) return err;
      }
    }
    return null;
  })();

  const canSubmit = permitted && allEdited && !formValidationError;

  const handleTextChange = (value: string) => {
    setEditedByPath((prev) => ({ ...prev, [currentPath]: value }));
  };

  const handleFormChange = (updatedForm: unknown) => {
    const serialized =
      typeof updatedForm === 'string' ? updatedForm : JSON.stringify(updatedForm, null, 2);
    const parsed = isHumanForm(serialized);
    setEditedByPath((prev) => ({ ...prev, [currentPath]: serialized }));
    if (parsed) {
      setFormsByPath((prev) => ({ ...prev, [currentPath]: parsed }));
    }
  };

  const submitInput = async () => {
    if (!gate || !gate.gate_id || !canSubmit) return;
    setSubmitting(true);
    try {
      const artifactPayload: GateSubmitInputArtifact[] = artifacts.map((a) => {
        const edited = editedByPath[a.path];
        return {
          artifact_key: a.artifact_key,
          path: a.path,
          scope: a.scope || 'run',
          content_base64: encodeBase64Utf8(
            edited !== undefined ? edited : a.content || '',
          ),
        };
      });
      await onSubmitInput(gate.gate_id, {
        expected_gate_version: gate.resource_version || 0,
        artifacts: artifactPayload,
        comment: t('pipeline.inputSubmittedComment'),
      });
      message.success(t('pipeline.inputSubmitted'));
      onDone();
    } catch (err) {
      message.errorFrom(err as Error, t('pipeline.failedSubmitInput'));
    } finally {
      setSubmitting(false);
    }
  };

  if (artifacts.length === 0) {
    return (
      <div className="vp-inline-gate-panel">
        <Button type="primary" disabled={!permitted} loading={submitting} onClick={submitInput}>
          {t('pipeline.submitInput')}
        </Button>
      </div>
    );
  }

  return (
    <div className="vp-inline-gate-panel">
      {gate?.payload?.user_instructions && (
        <div className="vp-inline-gate-instructions">{gate.payload.user_instructions}</div>
      )}
      {artifacts.length > 1 && (
        <div className="vp-inline-gate-steps">
          {artifacts.map((a, idx) => (
            <button
              key={a.path}
              type="button"
              className={`vp-inline-gate-step ${idx === currentIndex ? 'is-current' : ''} ${editedByPath[a.path] !== undefined ? 'is-done' : ''}`}
              onClick={() => setCurrentIndex(idx)}
            >
              {idx + 1}
            </button>
          ))}
        </div>
      )}
      <div className="vp-inline-gate-artifact-label">{currentPath}</div>
      {parsedForm ? (
        <HumanFormViewer formJson={parsedForm} onChange={handleFormChange} readOnly={!permitted} />
      ) : (
        <Input.TextArea
          readOnly={!permitted}
          value={currentValue}
          onChange={(e) => handleTextChange(e.target.value)}
          autoSize={{ minRows: 4, maxRows: 10 }}
          className="vp-inline-gate-textarea"
        />
      )}
      <Space className="vp-inline-gate-actions">
        {currentIndex > 0 && <Button onClick={() => setCurrentIndex((i) => i - 1)}>{t('pipeline.prev')}</Button>}
        {currentIndex < artifacts.length - 1 && (
          <Button type="default" onClick={() => setCurrentIndex((i) => i + 1)}>
            {t('pipeline.next')}
          </Button>
        )}
        {currentIndex === artifacts.length - 1 && (
          <Button
            type="primary"
            disabled={!canSubmit}
            loading={submitting}
            onClick={submitInput}
            title={formValidationError || (!allEdited ? t('pipeline.editAllArtifactsFirst') : undefined)}
          >
            {t('pipeline.submitInput')}
          </Button>
        )}
      </Space>
    </div>
  );
}

function ProductOwnerApprovalGatePanel({
  permitted,
  canReplay,
  gate,
  onDone,
  onApprove,
}: {
  gate: CurrentGate;
  permitted: boolean;
  canReplay: boolean;
  onDone: () => void;
  onApprove: (
    gateId: string,
    payload: {
      expected_gate_version: number;
      comment: string;
      reviewed_artifact_version_ids: string[];
    },
    idempotencyKey: string,
  ) => Promise<void>;
}): JSX.Element {
  const { t } = useTranslation();
  const [comment, setComment] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [canRetry, setCanRetry] = useState(false);
  const pending = useRef<{ key: string; payload: Parameters<typeof onApprove>[1] } | null>(null);

  // A reserved operation can still replay when the server forbids starting another approval.
  const canSubmit = permitted || (canRetry && canReplay);
  const approve = async () => {
    if (!gate || !gate.gate_id || !canSubmit) return;
    setSubmitting(true);
    try {
      // A lost response must replay the original command, even after polling updates its version.
      const request = pending.current ?? {
        key: idempotencyHeader(),
        payload: { expected_gate_version: gate.resource_version || 0, comment, reviewed_artifact_version_ids: [] },
      };
      pending.current = request;
      await onApprove(gate.gate_id, request.payload, request.key);
      pending.current = null;
      setCanRetry(false);
      message.success(t('pipeline.approved'));
      onDone();
    } catch (err) {
      const status = (err as Error & { status?: number }).status;
      const retryable = status === undefined || status >= 500;
      if (!retryable) pending.current = null;
      setCanRetry(retryable);
      message.errorFrom(err as Error, t('pipeline.failedApproveGate'));
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="vp-inline-gate-panel">
      {gate?.payload?.user_instructions && (
        <div className="vp-inline-gate-instructions">{gate.payload.user_instructions}</div>
      )}
      <Input.TextArea
        readOnly={!permitted || submitting || canRetry}
        value={comment}
        onChange={(e) => setComment(e.target.value)}
        placeholder={t('pipeline.commentOptional')}
        autoSize={{ minRows: 2, maxRows: 4 }}
        className="vp-inline-gate-textarea"
      />
      <div className="vp-inline-gate-actions">
        <Button type="primary" disabled={!canSubmit} loading={submitting} onClick={approve}>
          {t(canRetry ? 'common.retry' : 'common.approve')}
        </Button>
      </div>
    </div>
  );
}

function encodeBase64Utf8(value: string): string {
  const bytes = new TextEncoder().encode(value);
  let binary = '';
  bytes.forEach((byte) => {
    binary += String.fromCharCode(byte);
  });
  return btoa(binary);
}
