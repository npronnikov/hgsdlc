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
import { DISCARD_DESTRUCTIVE_WARNING, EMPTY_REQUEST_DRAFT, formatRange } from './gateUtils.js';

const { Text } = Typography;

// "Request Rework" Modal (add-request, scope file/selection) — вынесено 1:1 из HumanGatePanel.jsx.
// Открывается либо кнопкой "+ Add request" (не показана в текущей главной панели — оставлено на
// будущее использование), либо контекстным меню workbench (openAddRequestFromContext из useGate).
export function RequestReworkModal({
  open,
  draft,
  onDraftChange,
  onOk,
  onCancel,
  getContainer,
}) {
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
          <pre className="code-block" style={{ margin: 0, maxHeight: 220, overflow: 'auto' }}>{draft.selectedText || '—'}</pre>
          <Input.TextArea
            rows={4}
            value={draft.instruction}
            onChange={(event) => onDraftChange((prev) => ({ ...prev, instruction: event.target.value }))}
            placeholder="Describe what should be reworked in this fragment"
          />
        </Space>
      ) : (
        <Space direction="vertical" size={10} style={{ width: '100%' }}>
          <Text>Rework will be requested for the whole file.</Text>
          <Input.TextArea
            rows={4}
            value={draft.instruction}
            onChange={(event) => onDraftChange((prev) => ({ ...prev, instruction: event.target.value }))}
            placeholder="Describe what should be reworked in the file"
          />
        </Space>
      )}
    </Modal>
  );
}

// Collapse-список уже добавленных rework-запросов (reworkItems в оригинале) — вынесено 1:1 из
// HumanGatePanel.jsx. Рендерится внутри rework-Drawer, когда canUseRework и есть хотя бы один запрос.
export function ReworkRequestList({ requests, onRemove }) {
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
        <Text><Text strong>Instruction:</Text> {request.instruction}</Text>
        {request.selectedText && (
          <pre className="code-block" style={{ margin: 0, maxHeight: 220, overflow: 'auto' }}>{request.selectedText}</pre>
        )}
      </Space>
    ),
  }));

  if (requests.length === 0) {
    return <Text type="secondary">No rework requests added yet.</Text>;
  }
  return <Collapse items={items} />;
}

// Блок "Changes handling policy" + "Session policy" из rework-Drawer — вынесено 1:1 из
// HumanGatePanel.jsx.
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
}) {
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
        {reworkDiscardBlocked && (
          <Text type="danger">{reworkDiscardBlockedReason}</Text>
        )}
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

// Декорации для активного файла (glyph/line-маркеры на диапазонах rework-запросов) — чистая
// функция, извлечённая по форме из useGate.reworkDecorations (Фаза 2), чтобы её можно было
// переиспользовать/тестировать отдельно от хука. useGate по-прежнему считает reworkDecorations
// сам (не меняли useGate.js по заданию Task 5) — эта функция не используется в текущем проводе
// HumanGatePanel.jsx, она предоставлена как самостоятельный строительный блок для capabilities
// (см. task-5-brief.md, SYNC-POINT c Фазой 4), не как замена уже посчитанного значения из хука.
export function buildReworkDecorations({ reworkRequests, selectedPath }) {
  if (!selectedPath) {
    return [];
  }
  const matches = (a, b) => {
    if (!a || !b) return false;
    return a === b || a.endsWith(`/${b}`) || b.endsWith(`/${a}`);
  };
  return (reworkRequests || [])
    .filter((request) => {
      const path = request?.path || '';
      return matches(path, selectedPath) || matches(selectedPath, path);
    })
    .map((request, index) => ({
      startLineNumber: Number.isInteger(request?.range?.startLineNumber) && request.range.startLineNumber > 0
        ? request.range.startLineNumber
        : 1,
      message: `Rework request #${index + 1}\n\n${request.instruction || ''}`,
      range: request.range,
    }));
}

// Контекстное меню "Request Rework" для capabilities.contextMenu — фабрика, которая просто
// закрывает переданный onRequestRework, если пользователю разрешён rework. Форма соответствует
// openAddRequestFromContext из useGate (Фаза 2), которая уже подключена в HumanGatePanel.jsx через
// проп contextMenu воркбенча.
export function buildReworkContextMenu({ canUseRework, onRequestRework }) {
  if (!canUseRework) {
    return undefined;
  }
  return onRequestRework;
}

// Объединяющий default-компонент: rework-Modal + список запросов + policy-контролы, собранные
// вместе для случаев, когда переиспользование по отдельности не требуется. HumanGatePanel.jsx
// использует именованные экспорты напрямую (Modal отдельно, список/policy — внутри общего
// approve/rework Drawer), поэтому default здесь не рендерится в текущем месте вызова, но
// сохраняет форму, предписанную брифом Task 5.
export default function GateReworkPanel({
  addRequestModalOpen,
  requestDraft,
  setRequestDraft,
  addReworkRequest,
  setAddRequestModalOpen,
  reworkRequests,
  removeReworkRequest,
  keepChanges,
  handleKeepChangesToggle,
  submitting,
  reworkMode,
  reworkDiscardBlocked,
  reworkDiscardBlockedReason,
  showSessionPolicySelector,
  reworkSessionPolicy,
  setReworkSessionPolicy,
  effectiveSessionPolicy,
  isSharedRunSessionMode,
  getContainer,
}) {
  return (
    <>
      <RequestReworkModal
        open={addRequestModalOpen}
        draft={requestDraft}
        onDraftChange={setRequestDraft}
        onOk={addReworkRequest}
        onCancel={() => {
          setAddRequestModalOpen(false);
          setRequestDraft(EMPTY_REQUEST_DRAFT);
        }}
        getContainer={getContainer}
      />
      <ReworkRequestList requests={reworkRequests} onRemove={removeReworkRequest} />
      <ReworkPolicyControls
        keepChanges={keepChanges}
        onKeepChangesToggle={handleKeepChangesToggle}
        submitting={submitting}
        reworkMode={reworkMode}
        reworkDiscardBlocked={reworkDiscardBlocked}
        reworkDiscardBlockedReason={reworkDiscardBlockedReason}
        showSessionPolicySelector={showSessionPolicySelector}
        reworkSessionPolicy={reworkSessionPolicy}
        onSessionPolicyChange={setReworkSessionPolicy}
        effectiveSessionPolicy={effectiveSessionPolicy}
        isSharedRunSessionMode={isSharedRunSessionMode}
      />
    </>
  );
}
