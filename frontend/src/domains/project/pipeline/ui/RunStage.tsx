/**
 * RunStage — state-less блок live run panel (центральная зона во время прогона).
 * Порт дословный render-блоков `renderLiveRunPanel` / `renderStageSkeleton`
 * и компонентов `ProductOwnerInputGatePanel` / `ProductOwnerApprovalGatePanel`
 * из pages/ProductPipelineMvp.jsx.
 *
 * Замыкает в себе gate-submit logic (input/approval) — но state только локальный
 * на submit (loading), безусловно вызывает callbacks из useProductPipeline.
 */

import { useState } from 'react';
import { Button, Input, Space, Typography } from 'antd';
import {
  HumanFormViewer,
  isHumanForm,
  validateHumanForm,
  message,
} from '@shared/index';
import {
  STAGE_ROTATING_MESSAGES,
  useGateActions,
  type RunRecord,
  type GateSubmitInputArtifact,
} from '../hooks';

const { Title, Text } = Typography;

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
  currentGate: CurrentGate | null | undefined;
  progressMessageIndex: number;
  isFlowFinished: boolean;
  onGateDone: () => void;
}

export function RunStage(props: RunStageProps): JSX.Element {
  const {
    activeRunId,
    currentNodeTitle,
    currentProjectName,
    statusText,
    elapsedRunTimeLabel,
    hasHumanGate,
    showsInlineHumanInputPanel,
    showsInlineGatePanel,
    currentGate,
    progressMessageIndex,
    isFlowFinished,
    onGateDone,
  } = props;
  const gateActions = useGateActions();

  if (!activeRunId) {
    return renderStageSkeleton('Spinning up delivery pipeline', 'Submitting run request…');
  }

  const rotatingProgressMessage = isFlowFinished
    ? 'Flow completed, you can watch results now'
    : STAGE_ROTATING_MESSAGES[progressMessageIndex % STAGE_ROTATING_MESSAGES.length];

  return (
    <div className={`vp-center-panel vp-live-run-panel ${showsInlineHumanInputPanel ? 'is-human-input' : ''}`}>
      <Text className="vp-stage-kicker">Pipeline status</Text>
      <Title level={3} className="vp-stage-title">
        {currentNodeTitle || 'Spinning up delivery pipeline'}
      </Title>
      <Text className="vp-stage-live-text">{statusText}</Text>
      <Text className="vp-live-run-meta mono">
        {currentProjectName ? `${currentProjectName} · ` : ''}
        Run {activeRunId.slice(0, 12)}
        {elapsedRunTimeLabel ? ` · ${elapsedRunTimeLabel}` : ''}
      </Text>

      {!hasHumanGate && (
        <div className="vp-live-message-strip">
          <Text key={isFlowFinished ? 'flow-finished' : progressMessageIndex} className="vp-live-message-text">
            {rotatingProgressMessage}
          </Text>
        </div>
      )}

      {showsInlineGatePanel && currentGate?.gate_kind === 'human_input' && (
        <ProductOwnerInputGatePanel gate={currentGate} onDone={onGateDone} onSubmitInput={gateActions.submitInput} />
      )}
      {showsInlineGatePanel && currentGate?.gate_kind === 'human_approval' && (
        <ProductOwnerApprovalGatePanel gate={currentGate} onDone={onGateDone} onApprove={gateActions.approve} />
      )}
    </div>
  );
}

function renderStageSkeleton(title: string, dynamicText: string): JSX.Element {
  return (
    <div className="vp-center-panel vp-center-panel-skeleton">
      <Text className="vp-stage-kicker">Pipeline status</Text>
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
  gate,
  onDone,
  onSubmitInput,
}: {
  gate: CurrentGate;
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

  const canSubmit = allEdited && !formValidationError;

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
        comment: 'submitted from product pipeline',
      });
      message.success('Input submitted');
      onDone();
    } catch (err) {
      message.errorFrom(err as Error, 'Failed to submit input');
    } finally {
      setSubmitting(false);
    }
  };

  if (artifacts.length === 0) {
    return (
      <div className="vp-inline-gate-panel">
        <Button type="primary" loading={submitting} onClick={submitInput}>
          Submit input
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
        <HumanFormViewer formJson={parsedForm} onChange={handleFormChange} />
      ) : (
        <Input.TextArea
          value={currentValue}
          onChange={(e) => handleTextChange(e.target.value)}
          autoSize={{ minRows: 4, maxRows: 10 }}
          className="vp-inline-gate-textarea"
        />
      )}
      <Space className="vp-inline-gate-actions">
        {currentIndex > 0 && <Button onClick={() => setCurrentIndex((i) => i - 1)}>Prev</Button>}
        {currentIndex < artifacts.length - 1 && (
          <Button type="default" onClick={() => setCurrentIndex((i) => i + 1)}>
            Next
          </Button>
        )}
        {currentIndex === artifacts.length - 1 && (
          <Button
            type="primary"
            disabled={!canSubmit}
            loading={submitting}
            onClick={submitInput}
            title={formValidationError || (!allEdited ? 'Edit all artifacts first' : undefined)}
          >
            Submit input
          </Button>
        )}
      </Space>
    </div>
  );
}

function ProductOwnerApprovalGatePanel({
  gate,
  onDone,
  onApprove,
}: {
  gate: CurrentGate;
  onDone: () => void;
  onApprove: (
    gateId: string,
    payload: {
      expected_gate_version: number;
      comment: string;
      reviewed_artifact_version_ids: string[];
    },
  ) => Promise<void>;
}): JSX.Element {
  const [comment, setComment] = useState('');
  const [submitting, setSubmitting] = useState(false);

  const approve = async () => {
    if (!gate || !gate.gate_id) return;
    setSubmitting(true);
    try {
      await onApprove(gate.gate_id, {
        expected_gate_version: gate.resource_version || 0,
        comment,
        reviewed_artifact_version_ids: [],
      });
      message.success('Approved');
      onDone();
    } catch (err) {
      message.errorFrom(err as Error, 'Failed to approve gate');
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
        value={comment}
        onChange={(e) => setComment(e.target.value)}
        placeholder="Comment (optional)"
        autoSize={{ minRows: 2, maxRows: 4 }}
        className="vp-inline-gate-textarea"
      />
      <div className="vp-inline-gate-actions">
        <Button type="primary" loading={submitting} onClick={approve}>
          Approve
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
