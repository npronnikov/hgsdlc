import { Button, Drawer, Input, Select, Typography } from 'antd';
import { SendOutlined } from '@ant-design/icons';
import { MarkdownPreview } from '@shared/index';
import type { ChatMessage, ChatModelOption, ChatSessionOption } from '../model/types';

const { Text } = Typography;
const EMPTY_AGENT_MESSAGE =
  'Ask agent cannot modify files from this chat. Use Request Rework or Human Takeover to change files.';

function AgentMessage({ content }: { content?: string }): JSX.Element {
  const text = String(content || '');
  if (!text.trim()) {
    return <Text type="secondary">{EMPTY_AGENT_MESSAGE}</Text>;
  }
  return <MarkdownPreview markdown={text} className="gate-chat-message-markdown" />;
}

export interface GateChatProps {
  open: boolean;
  onClose: () => void;
  history?: ChatMessage[];
  input?: string;
  onInputChange: (value: string) => void;
  model?: string;
  modelOptions?: ChatModelOption[];
  onModelChange: (value: string) => void;
  session?: string;
  sessionOptions?: ChatSessionOption[];
  onSessionChange: (value: string) => void;
  loading?: boolean;
  onSend: () => void;
  bottomRef: React.RefObject<HTMLDivElement>;
  getContainer: false | HTMLElement;
}

export function GateChat({
  open,
  onClose,
  history = [],
  input = '',
  onInputChange,
  model = '',
  modelOptions = [],
  onModelChange,
  session = '',
  sessionOptions = [],
  onSessionChange,
  loading = false,
  onSend,
  bottomRef,
  getContainer,
}: GateChatProps): JSX.Element {
  const normalizedModelOptions = (Array.isArray(modelOptions) ? modelOptions : [])
    .map((option) => {
      const value = option?.model_id || option?.modelId || option?.value || '';
      if (!value) {
        return null;
      }
      return {
        value,
        label: option?.name || option?.label || value,
        title: option?.description || option?.name || value,
      };
    })
    .filter((option): option is { value: string; label: string; title: string } => option !== null);
  const selectOptions =
    model && !normalizedModelOptions.some((option) => option.value === model)
      ? [{ value: model, label: model, title: model }, ...normalizedModelOptions]
      : normalizedModelOptions;
  const normalizedSessionOptions = (Array.isArray(sessionOptions) ? sessionOptions : [])
    .map((option) => {
      const value = option?.session_id || option?.sessionId || option?.value || '';
      if (!value) {
        return null;
      }
      return {
        value,
        label:
          option?.label ||
          `${option?.node_id || option?.nodeId || 'ai'} · attempt ${option?.attempt_no || option?.attemptNo || 1}`,
        title: value,
      };
    })
    .filter((option): option is { value: string; label: string; title: string } => option !== null);
  const sessionSelectOptions =
    session && !normalizedSessionOptions.some((option) => option.value === session)
      ? [{ value: session, label: session, title: session }, ...normalizedSessionOptions]
      : normalizedSessionOptions;

  return (
    <Drawer
      title="Ask agent"
      placement="right"
      width={480}
      getContainer={getContainer}
      open={open}
      onClose={onClose}
      styles={{ body: { display: 'flex', flexDirection: 'column', padding: 0, height: '100%' } }}
    >
      <div style={{ flex: 1, overflowY: 'auto', padding: '16px 16px 0' }}>
        {history.length === 0 && !loading && (
          <Text type="secondary">Ask any question about the changes made by the agent.</Text>
        )}
        {history.map((msg) => (
          <div
            key={msg.id}
            style={{
              marginBottom: 12,
              display: 'flex',
              flexDirection: 'column',
              alignItems: msg.role === 'user' ? 'flex-end' : 'flex-start',
            }}
          >
            <div
              style={{
                maxWidth: '85%',
                padding: '8px 12px',
                borderRadius: 8,
                background: msg.role === 'user' ? 'var(--primary)' : 'var(--surface-2)',
                color: msg.role === 'user' ? 'var(--btn-primary-text)' : 'var(--text)',
                whiteSpace: msg.role === 'user' ? 'pre-wrap' : 'normal',
                wordBreak: 'break-word',
                fontSize: 13,
              }}
              className={msg.role === 'agent' ? 'gate-chat-message-markdown' : undefined}
            >
              {msg.role === 'agent' ? <AgentMessage content={msg.content} /> : msg.content}
            </div>
          </div>
        ))}
        {loading && (
          <div style={{ marginBottom: 12 }}>
            <Text type="secondary" style={{ fontSize: 12 }}>
              Agent is thinking…
            </Text>
          </div>
        )}
        <div ref={bottomRef} />
      </div>
      <div style={{ padding: 12, borderTop: '1px solid var(--border)' }}>
        <div style={{ display: 'flex', gap: 8, marginBottom: 8 }}>
          <Select
            showSearch
            value={session || undefined}
            onChange={(value) => onSessionChange?.(value || '')}
            placeholder="Session"
            disabled={loading}
            optionFilterProp="label"
            notFoundContent="No upstream AI sessions"
            style={{ flex: 1, minWidth: 0 }}
            options={sessionSelectOptions}
          />
          <Select
            allowClear
            showSearch
            value={model || undefined}
            onChange={(value) => onModelChange?.(value || '')}
            placeholder="Default model"
            disabled={loading}
            optionFilterProp="label"
            notFoundContent="ACP runtime did not report models"
            style={{ flex: 1, minWidth: 0 }}
            options={selectOptions}
          />
        </div>
        <Input.TextArea
          rows={3}
          value={input}
          onChange={(e) => onInputChange(e.target.value)}
          placeholder="Ask about the changes…"
          disabled={loading}
          onKeyDown={(e) => {
            if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
              e.preventDefault();
              onSend();
            }
          }}
          style={{ marginBottom: 8 }}
        />
        <Button
          type="primary"
          icon={<SendOutlined />}
          onClick={onSend}
          loading={loading}
          disabled={!input.trim()}
          block
        >
          Send
        </Button>
      </div>
    </Drawer>
  );
}

export default GateChat;
