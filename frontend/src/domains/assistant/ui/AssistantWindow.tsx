import { useCallback } from 'react';
import { Rnd } from 'react-rnd';
import { Button, theme } from 'antd';
import { ClearOutlined, CloseOutlined, SafetyOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import { AssistantMessageList } from './AssistantMessageList';
import { AssistantInput } from './AssistantInput';
import { AssistantToolbar } from './AssistantToolbar';
import { AssistantConversationBar } from './AssistantConversationBar';
import { useAssistantChat, useAssistantMode, useAssistantPageContext, useConversationProposals } from '../hooks';

const WIDTH = 380;
const HEIGHT = 540;

// react-rnd is uncontrolled (default geometry only); the wrapper passes page clicks through (pointer-events:none).
export function AssistantWindow({ onClose }: { onClose: () => void }): JSX.Element {
  const { t } = useTranslation();
  const { token } = theme.useToken();
  const assistantMode = useAssistantMode();
  const pageCtx = useAssistantPageContext();
  const chat = useAssistantChat({ ...assistantMode, pageCtx });

  const isChat = assistantMode.mode === 'chat';
  // FEAT-1: proposal cards for the active conversation (chat mode only).
  const proposals = useConversationProposals(isChat ? chat.activeConversationId : null);
  // In chat mode the trash button deletes the active conversation; in gate
  // mode it stays "clear local view" (unchanged behavior).
  const clearLabel = isChat ? t('assistant.delete_conversation') : t('assistant.clear');
  // GATE conversations are read-only from the assistant surface (backend rejects posts).
  const activeConversation = isChat
    ? chat.conversations.find((c) => c.id === chat.activeConversationId) ?? null
    : null;
  const isActiveGate = !!activeConversation && activeConversation.kind === 'GATE';
  const sendDisabled = chat.isTyping || assistantMode.resolving || !chat.ready || isActiveGate;

  // a11y (#23): return focus to the launcher button when the window closes, so
  // keyboard users aren't dropped onto the body after the input unmounts.
  const closeAndRefocus = useCallback(() => {
    onClose();
    requestAnimationFrame(() => {
      const launcher = document.querySelector<HTMLElement>(
        `[data-testid="${TESTIDS.assistant.launcher}"]`,
      );
      (launcher?.querySelector('button') ?? launcher)?.focus();
    });
  }, [onClose]);

  return (
    <div style={{ position: 'fixed', inset: 0, pointerEvents: 'none', zIndex: 1030 }}>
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
            role="dialog"
            aria-modal="false"
            aria-label={t('assistant.title')}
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
                  onClick={closeAndRefocus}
                  onMouseDown={(e) => e.stopPropagation()}
                />
              </span>
            </header>

            {isChat && (
              <AssistantConversationBar
                conversations={chat.conversations}
                activeId={chat.activeConversationId}
                loading={chat.conversationsLoading}
                disabled={chat.isTyping}
                onSelect={chat.selectConversation}
                onNew={chat.newChat}
                onRename={chat.renameConversation}
                hasMore={chat.hasMoreConversations}
                loadingMore={chat.loadingMoreConversations}
                onLoadMore={chat.loadMoreConversations}
              />
            )}

            <AssistantMessageList
              messages={chat.messages}
              isTyping={chat.isTyping}
              error={chat.error}
              activeThreadKey={chat.activeThreadKey}
              hasMore={chat.hasMoreMessages}
              loadingMore={chat.loadingMoreMessages}
              onLoadMore={chat.loadMoreMessages}
              proposals={proposals.pending}
              decidingProposalId={proposals.decidingId}
              onDecideProposal={(id, action) => {
                void proposals.decide(id, action);
              }}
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

            {isChat && isActiveGate && (
              <div
                data-testid={TESTIDS.assistant.readOnly}
                style={{
                  padding: '6px 12px',
                  fontSize: token.fontSizeSM,
                  color: token.colorTextTertiary,
                  display: 'flex',
                  alignItems: 'center',
                  gap: 6,
                }}
              >
                <SafetyOutlined />
                {t('assistant.read_only')}
              </div>
            )}

            <AssistantInput
              onSend={chat.send}
              disabled={sendDisabled}
              draft={chat.draft}
              onDraftChange={chat.setDraft}
            />
          </div>
        </Rnd>
      </div>
    </div>
  );
}
