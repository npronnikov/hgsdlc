import {
  Button,
  Collapse,
  Input,
  Modal,
  Select,
  Space,
  Switch,
  Tag,
  Typography,
} from 'antd';
import { DeleteOutlined } from '@ant-design/icons';
import { DISCARD_DESTRUCTIVE_WARNING, formatRange } from '../model/gateUtils';
import type { RequestDraft, ReworkRequest, SubmittingKind } from '../model/types';

const { Text } = Typography;

// "Request Rework" Modal (add-request, scope file/selection) — вынесено 1:1 из HumanGatePanel.jsx.
export interface RequestReworkModalProps {
  open: boolean;
  draft: RequestDraft;
  onDraftChange: (updater: (prev: RequestDraft) => RequestDraft) => void;
  onOk: () => void;
  onCancel: () => void;
  getContainer: false | HTMLElement;
}

export function RequestReworkModal({
  open,
  draft,
  onDraftChange,
  onOk,
  onCancel,
  getContainer,
}: RequestReworkModalProps): JSX.Element {
  return (
    <Modal
      title="Request Rework"
      open={open}
      getContainer={getContainer}
      onCancel={onCancel}
      onOk={onOk}
      okText="Add request"
      okButtonProps={{ disabled: !(draft.instruction || '').trim() }}
    >
      {draft.scope === 'selection' ? (
        <Space direction="vertical" size={10} style={{ width: '100%' }}>
          <Text>Rework will be requested only for the selected code fragment.</Text>
          <pre className="code-block" style={{ margin: 0, maxHeight: 220, overflow: 'auto' }}>
            {draft.selectedText || '—'}
          </pre>
          <Input.TextArea
            autoSize={{ minRows: 4, maxRows: 12 }}
            value={draft.instruction}
            onChange={(event) =>
              onDraftChange((prev) => ({ ...prev, instruction: event.target.value }))
            }
            placeholder="Describe what should be reworked in this fragment"
          />
        </Space>
      ) : (
        <Space direction="vertical" size={10} style={{ width: '100%' }}>
          <Text>Rework will be requested for the whole file.</Text>
          <Input.TextArea
            autoSize={{ minRows: 4, maxRows: 12 }}
            value={draft.instruction}
            onChange={(event) =>
              onDraftChange((prev) => ({ ...prev, instruction: event.target.value }))
            }
            placeholder="Describe what should be reworked in the file"
          />
        </Space>
      )}
    </Modal>
  );
}

// Collapse-список уже добавленных rework-запросов (reworkItems в оригинале).
export interface ReworkRequestListProps {
  requests: ReworkRequest[];
  onRemove: (id: string) => void;
}

export function ReworkRequestList({
  requests,
  onRemove,
}: ReworkRequestListProps): JSX.Element {
  const items = requests.map((request, idx) => ({
    key: request.id,
    label: `#${idx + 1} • ${request.path} • ${request.scope}`,
    extra: (
      <Button
        type="text"
        danger
        size="small"
        icon={<DeleteOutlined />}
        onClick={(event) => {
          event.stopPropagation();
          onRemove(request.id);
        }}
      />
    ),
    children: (
      <Space direction="vertical" size={8} style={{ width: '100%' }}>
        {request.range && <Text type="secondary">Range: {formatRange(request.range)}</Text>}
        <Text>
          <Text strong>Instruction:</Text> {request.instruction}
        </Text>
        {request.selectedText && (
          <pre className="code-block" style={{ margin: 0, maxHeight: 220, overflow: 'auto' }}>
            {request.selectedText}
          </pre>
        )}
      </Space>
    ),
  }));

  if (requests.length === 0) {
    return <Text type="secondary">No rework requests added yet.</Text>;
  }
  return <Collapse items={items} />;
}

// Блок "Changes handling policy" + "Session policy" из rework-Drawer.
export interface ReworkPolicyControlsProps {
  keepChanges: boolean;
  onKeepChangesToggle: (checked: boolean) => void;
  submitting: SubmittingKind;
  reworkMode: 'keep' | 'discard';
  reworkDiscardBlocked: boolean;
  reworkDiscardBlockedReason: string;
  showSessionPolicySelector: boolean;
  reworkSessionPolicy: string;
  onSessionPolicyChange: (value: string) => void;
  effectiveSessionPolicy: string;
  isSharedRunSessionMode: boolean;
}

export function ReworkPolicyControls({
  keepChanges,
  onKeepChangesToggle,
  submitting,
  reworkMode,
  reworkDiscardBlocked,
  reworkDiscardBlockedReason,
  showSessionPolicySelector,
  reworkSessionPolicy,
  onSessionPolicyChange,
  effectiveSessionPolicy,
  isSharedRunSessionMode,
}: ReworkPolicyControlsProps): JSX.Element {
  const isDiscardPolicy = reworkMode === 'discard';
  return (
    <>
      <Text className="muted">Changes handling policy</Text>
      <div style={{ display: 'grid', gap: 6 }}>
        <Tag color={isDiscardPolicy ? 'orange' : 'blue'} style={{ width: 'fit-content' }}>
          {isDiscardPolicy ? 'Discard to checkpoint' : 'Keep changes'}
        </Tag>
        <Switch
          checked={keepChanges}
          onChange={onKeepChangesToggle}
          disabled={submitting !== null}
          checkedChildren="Keep"
          unCheckedChildren="Discard"
          style={{ width: 'fit-content' }}
        />
        {reworkDiscardBlocked && <Text type="danger">{reworkDiscardBlockedReason}</Text>}
        {!reworkDiscardBlocked && isDiscardPolicy && (
          <Text type="warning">{DISCARD_DESTRUCTIVE_WARNING}</Text>
        )}
      </div>

      <Text className="muted">Session policy</Text>
      {showSessionPolicySelector ? (
        <Select
          value={reworkSessionPolicy}
          onChange={onSessionPolicyChange}
          disabled={submitting !== null}
          options={[
            { value: 'resume_previous_session', label: 'Resume Previous Session' },
            { value: 'new_session', label: 'Start New Session' },
          ]}
        />
      ) : (
        <div style={{ display: 'grid', gap: 6 }}>
          <Tag style={{ width: 'fit-content' }}>
            {effectiveSessionPolicy === 'new_session' ? 'Start New Session' : 'Resume Previous Session'}
          </Tag>
          {keepChanges && isSharedRunSessionMode && (
            <Text type="secondary">Session mode is fixed at run level.</Text>
          )}
        </div>
      )}
    </>
  );
}
