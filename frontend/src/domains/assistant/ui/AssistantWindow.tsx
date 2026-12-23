import { createPortal } from 'react-dom';
import type { Targets } from '../hooks/embeddedChat';
import { useCallback, useEffect, useRef, useState } from 'react';
import type { useAssistantSplit } from '../hooks/useAssistantSplit';
import { AssistantSidebar } from './AssistantSidebar';
import { Button, theme } from 'antd';
import { ClearOutlined, SafetyOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import { AssistantMessageList } from './AssistantMessageList';
import { AssistantInput } from './AssistantInput';
import { AssistantToolbar } from './AssistantToolbar';
import { AssistantConversationBar } from './AssistantConversationBar';
import {
  useAssistantChat,
  useAssistantMode,
  useAssistantPageContext,
  useConversationProposals,
  useRunGateRows,
  isGateOpenForChat,
} from '../hooks';
import type { AssistantMode, AssistantScope } from '../hooks';
import { deriveContextKey } from '../model';

const SCOPE_STORAGE_KEY = 'hg-assistant-scope';

const readStoredScope = (): AssistantScope => {
  try {
    return localStorage.getItem(SCOPE_STORAGE_KEY) === 'all' ? 'all' : 'context';
  } catch {
    return 'context';
  }
};

export interface AssistantWindowProps {
  layout: ReturnType<typeof useAssistantSplit>;
  pageId: string;
  onClose: () => void;
  targets?: Targets | null;
  hidden?: boolean;
}

export function AssistantWindow({ onClose, targets, hidden, layout, pageId }: AssistantWindowProps): JSX.Element | null {
  const { t } = useTranslation();
  const { token } = theme.useToken();
  const embedded = targets?.embedded;
  const assistantMode = useAssistantMode(targets, !hidden);
  const pageCtx = useAssistantPageContext();
  const contextKey = targets ? `run:${targets.runId}` : deriveContextKey(pageCtx);
  // The scope choice outlives the sidebar: closing/reopening keeps "All chats".
  const [scope, setScope] = useState<AssistantScope>(readStoredScope);
  useEffect(() => {
    try {
      localStorage.setItem(SCOPE_STORAGE_KEY, scope);
    } catch {
      // private mode — the pick just doesn't survive
    }
  }, [scope]);

  // Автономные gate-страницы (/human-gate…) форсят gate-режим без селектора; на
  // run-страницах режим выбирается строкой селектора (гейт-строка → gate-движок).
  const standaloneGate = assistantMode.mode === 'gate';
  const gateRows = useRunGateRows({
    visible: !hidden,
    enabled: assistantMode.gateTab,
    onAccessDenied: targets?.onAccessDenied,
    runId: assistantMode.runId,
    currentGateId: assistantMode.currentGateId,
  });
  const gateRowSelected = !standaloneGate && !!gateRows.selectedGateId;
  const mode: AssistantMode = standaloneGate ? 'gate' : gateRowSelected ? 'gate' : 'chat';
  const gateId = standaloneGate ? assistantMode.gateId : gateRows.selectedGateId;

  const chat = useAssistantChat({
    mode,
    visible: !hidden,
    // Outside the Run console, recheck Gate access before showing a cached
    // conversation after the sidebar has been closed.
    gateId: !targets && (hidden || assistantMode.resolving) ? null : gateId,
    runId: assistantMode.runId,
    resolving: assistantMode.resolving,
    pageCtx,
    contextKey,
    scope,
    listEnabled: !standaloneGate,
  });

  const isChat = mode === 'chat';
  // FEAT-1: proposal cards for the active conversation (chat mode only).
  const proposals = useConversationProposals(!hidden && isChat && chat.ready ? chat.activeConversationId : null);
  // In chat mode the trash button deletes the active conversation; in gate
  // mode it stays "clear local view" (unchanged behavior).
  const clearLabel = isChat ? t('assistant.delete_conversation') : t('assistant.clear');
  // Гейт-строка закрыта → вход запрещён, read_only-баннер.
  const selectedGateRow = gateRowSelected
    ? gateRows.rows.find((r) => r.gateId === gateRows.selectedGateId) ?? null
    : null;
  const gateReadOnly = gateRowSelected && (
    gateId !== assistantMode.currentGateId || !isGateOpenForChat(selectedGateRow?.status)
  );
  const sendDisabled = chat.isTyping || assistantMode.resolving || !chat.ready || gateReadOnly;

  // Выбор строки чата/нового чата снимает гейт-строку (панель возвращается в chat-режим).
  const selectConversation = useCallback(
    (id: string) => {
      gateRows.selectGate(null);
      chat.selectConversation(id);
    },
    [gateRows, chat],
  );
  const newChat = useCallback(() => {
    gateRows.selectGate(null);
    void chat.newChat();
  }, [gateRows, chat]);

  const conversations = (
    !standaloneGate && (
      <AssistantConversationBar
        compact={!!embedded}
        conversations={chat.conversations}
        activeId={gateRowSelected ? null : chat.activeConversationId}
        loading={chat.conversationsLoading}
        disabled={chat.isTyping || chat.conversationsLoading}
        onSelect={selectConversation}
        onNew={newChat}
        onRename={chat.renameConversation}
        hasMore={chat.hasMoreConversations}
        loadingMore={chat.loadingMoreConversations}
        onLoadMore={chat.loadMoreConversations}
        gateRows={gateRows.rows}
        activeGateId={gateRows.selectedGateId}
        onSelectGate={gateRows.selectGate}
        scope={scope}
        onScopeChange={setScope}
      />
    )
  );
  const readingPosition = useRef<{ key: string; top: number }>();
  const history = (
    <AssistantMessageList
      embedded={embedded}
      readingPosition={readingPosition}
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
  );
  const toolbar = (
    <>
      <AssistantToolbar
        compact={!!embedded}
        mode={mode}
        model={chat.model}
        modelOptions={chat.modelOptions}
        onModelChange={chat.setModel}
        session={chat.session}
        sessionOptions={chat.sessionOptions}
        dedicatedSession={chat.dedicatedSession}
        onSessionChange={chat.setSession}
        selectorsReady={chat.selectorsReady}
        contextHint={embedded ? '' : chat.contextHint}
        disabled={sendDisabled}
      />

      {gateReadOnly && (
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
    </>
  );
  const input = (
    <AssistantInput embedded={!!embedded}
      tools={embedded ? <div className="simple-tools">{conversations}{toolbar}</div> : undefined}
      placeholder={embedded ? t(isChat ? 'simpleRun.askRun' : 'simpleRun.askGate') : undefined}
      onSend={chat.send}
      disabled={sendDisabled}
      draft={chat.draft}
      onDraftChange={chat.setDraft}
    />
  );

  if (hidden) return null;
  if (embedded) {
    return <>
      {createPortal(history, embedded.history)}
      {createPortal(input, embedded.input)}
    </>;
  }

  return (
    <AssistantSidebar layout={layout} controls={pageId} onClose={onClose} actions={
      <Button size="small" type="text" data-testid={TESTIDS.assistant.clear} icon={<ClearOutlined />}
        aria-label={clearLabel} title={clearLabel} onClick={chat.clear} />
    }>
      {conversations}
      {history}
      {toolbar}
      {input}
    </AssistantSidebar>
  );
}
