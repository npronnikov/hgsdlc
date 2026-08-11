import { Rnd } from 'react-rnd';
import { Button, theme } from 'antd';
import { ClearOutlined, CloseOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import { AssistantMessageList } from './AssistantMessageList';
import { AssistantInput } from './AssistantInput';
import { AssistantToolbar } from './AssistantToolbar';
import { AssistantConversationBar } from './AssistantConversationBar';
import { useAssistantChat, useAssistantMode, useAssistantPageContext } from '../hooks';

const WIDTH = 380;
const HEIGHT = 540;

/**
 * Resizable + draggable chat window. react-rnd is used UNCONTROLLED (default
 * geometry only), so there is no size/position state to manage — drag and
 * resize are handled entirely by the library. The fixed full-viewport wrapper
 * lets page clicks pass through (pointer-events:none) while the window itself
 * stays interactive.
 */
export function AssistantWindow({ onClose }: { onClose: () => void }): JSX.Element {
  const { t } = useTranslation();
  const { token } = theme.useToken();
  const assistantMode = useAssistantMode();
  const pageCtx = useAssistantPageContext();
  const chat = useAssistantChat({ ...assistantMode, pageCtx });

  const isStub = assistantMode.mode === 'stub';
  // In stub mode the trash button deletes the active conversation; in gate
  // mode it stays "clear local view" (unchanged behavior).
  const clearLabel = isStub ? t('assistant.delete_conversation') : t('assistant.clear');
  const sendDisabled = chat.isTyping || assistantMode.resolving || !chat.ready;

  return (
    <div style={{ position: 'fixed', inset: 0, pointerEvents: 'none', zIndex: 999 }}>
      <div style={{ pointerEvents: 'auto' }}>
        <Rnd
          default={{
            x: Math.max(16, window.innerWidth - WIDTH - 32),
            y: Math.max(16, window.innerHeight - HEIGHT - 32),
            width: WIDTH,
            height: HEIGHT,
          }}
          bounds="window"
          minWidth={320}
          minHeight={360}
          dragHandleClassName="assistant-drag-handle"
        >
          <div
            data-testid={TESTIDS.assistant.window}
            style={{
              display: 'flex',
              flexDirection: 'column',
              height: '100%',
              background: token.colorBgElevated,
              border: `1px solid ${token.colorBorderSecondary}`,
              borderRadius: token.borderRadiusLG,
              boxShadow: token.boxShadowSecondary,
              overflow: 'hidden',
            }}
          >
            <header
              className="assistant-drag-handle"
              style={{
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'space-between',
                padding: '8px 12px',
                borderBottom: `1px solid ${token.colorBorderSecondary}`,
                cursor: 'move',
                userSelect: 'none',
                fontWeight: 600,
              }}
            >
              <span>{t('assistant.title')}</span>
              <span style={{ display: 'flex', gap: 4 }}>
                <Button
                  size="small"
                  type="text"
                  data-testid={TESTIDS.assistant.clear}
                  icon={<ClearOutlined />}
                  aria-label={clearLabel}
                  onClick={chat.clear}
                  onMouseDown={(e) => e.stopPropagation()}
                />
                <Button
                  size="small"
                  type="text"
                  data-testid={TESTIDS.assistant.close}
                  icon={<CloseOutlined />}
                  aria-label={t('common.close')}
                  onClick={onClose}
                  onMouseDown={(e) => e.stopPropagation()}
                />
              </span>
            </header>

            {isStub && (
              <AssistantConversationBar
                conversations={chat.conversations}
                activeId={chat.activeConversationId}
                loading={chat.conversationsLoading}
                disabled={chat.isTyping}
                onSelect={chat.selectConversation}
                onNew={chat.newChat}
              />
            )}

            <AssistantMessageList
              messages={chat.messages}
              isTyping={chat.isTyping}
              error={chat.error}
            />

            <AssistantToolbar
              mode={assistantMode.mode}
              model={chat.model}
              modelOptions={chat.modelOptions}
              onModelChange={chat.setModel}
              session={chat.session}
              sessionOptions={chat.sessionOptions}
              onSessionChange={chat.setSession}
              selectorsReady={chat.selectorsReady}
              contextHint={chat.contextHint}
              disabled={sendDisabled}
            />

            <AssistantInput onSend={chat.send} disabled={sendDisabled} />
          </div>
        </Rnd>
      </div>
    </div>
  );
}
