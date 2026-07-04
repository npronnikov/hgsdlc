import { Button, Drawer, Input, Typography } from 'antd';
import { SendOutlined } from '@ant-design/icons';

const { Text } = Typography;

export default function GateChat({
  open,
  onClose,
  history = [],
  input = '',
  onInputChange,
  loading = false,
  onSend,
  bottomRef,
  getContainer,
}) {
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
                whiteSpace: 'pre-wrap',
                wordBreak: 'break-word',
                fontSize: 13,
              }}
            >
              {msg.content}
            </div>
          </div>
        ))}
        {loading && (
          <div style={{ marginBottom: 12 }}>
            <Text type="secondary" style={{ fontSize: 12 }}>Agent is thinking…</Text>
          </div>
        )}
        <div ref={bottomRef} />
      </div>
      <div style={{ padding: 12, borderTop: '1px solid var(--border)' }}>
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
