import { useLayoutEffect, useRef, useState } from 'react';
import { Alert, Button, Input, Modal, Spin } from 'antd';
import { ArrowLeftOutlined, ClearOutlined, LockOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import { useAssistantChat, useConversationProposals } from '../hooks';
import type { AssistantPage } from '../hooks/useAssistantPage';
import type { useAssistantSplit } from '../hooks/useAssistantSplit';
import { AssistantContext } from './AssistantContext';
import { AssistantInput } from './AssistantInput';
import { AssistantMessageList } from './AssistantMessageList';
import { AssistantSidebar } from './AssistantSidebar';
import { AssistantModelSelect } from './AssistantToolbar';

export interface AssistantWindowProps {
  layout: ReturnType<typeof useAssistantSplit>;
  pageId: string;
  onClose: () => void;
  page: AssistantPage;
  hidden?: boolean;
}

export function AssistantWindow({ onClose, page, hidden, layout, pageId }: AssistantWindowProps) {
  const { t } = useTranslation();
  const chat = useAssistantChat(page, !hidden);
  const proposals = useConversationProposals(chat.ready && !page.gateId ? chat.id : null);
  const readingPosition = useRef<{ key: string; top: number }>();
  const [confirmId, setConfirmId] = useState<string | null>(null);
  const [contextOpen, setContextOpen] = useState(false);
  const canClear = chat.ready && !!chat.id && !!(chat.messages.length || chat.error) && !chat.readOnly &&
    !chat.isTyping && !chat.clearing && !proposals.decidingId;
  const disabled = chat.isTyping || chat.clearing || chat.readOnly;
  useLayoutEffect(() => {
    setContextOpen(false);
    setConfirmId(null);
  }, [chat.id, hidden]);

  if (hidden) return null;
  return (
    <AssistantSidebar layout={layout} controls={pageId} onClose={onClose} actions={
      <>
        {contextOpen && (
          <Button type="text" icon={<ArrowLeftOutlined />} data-testid={TESTIDS.assistant.contextBack}
            autoFocus title={t('assistant.back')} aria-label={t('assistant.back')} onClick={() => setContextOpen(false)} />
        )}
        <strong title={page.title} data-testid={TESTIDS.assistant.pageTitle}>{page.title}</strong>
        {!contextOpen && (
          <Button type="text" onClick={() => setContextOpen(true)}
            disabled={!chat.ready || chat.clearing} data-testid={TESTIDS.assistant.context}>
            {t('assistant.context')}
          </Button>
        )}
        <Button type="text" icon={<ClearOutlined />} onClick={() => setConfirmId(chat.id)}
          disabled={!canClear} loading={chat.clearing}
          aria-label={t('assistant.clear')} data-testid={TESTIDS.assistant.clear}
          title={t(chat.isTyping ? 'assistant.stopFirst' : 'assistant.clear')} />
      </>
    }>
      {!chat.ready ? (
        chat.error ? <Alert type="error" message={chat.error}
          action={<Button onClick={chat.refresh}>{t('common.retry')}</Button>} /> : <Spin />
      ) : contextOpen ? <AssistantContext page={page} chat={chat} /> : (
        <>
          <AssistantMessageList
            readingPosition={readingPosition}
            messages={chat.messages}
            newSessionAt={chat.newSessionAt}
            isTyping={chat.isTyping}
            error={chat.error}
            activeThreadKey={chat.id || page.key}
            hasMore={!!chat.nextCursor}
            loadingMore={chat.loadingMore}
            onLoadMore={chat.loadMore}
            proposals={proposals.pending}
            decidingProposalId={proposals.decidingId}
            onDecideProposal={(id, action) => { void proposals.decide(id, action); }}
          />
          <footer className="assistant-dock">
            {chat.readOnly && (
              <div className="assistant-context" data-testid={TESTIDS.assistant.readOnly}>
                <LockOutlined /> {t('assistant.read_only')}
              </div>
            )}
            {page.gateId && !chat.readOnly && (
              <details key={chat.id} className="assistant-diff">
                <summary>{t(chat.selectedDiff ? 'assistant.diffAttached' : 'assistant.addDiff')}</summary>
                <Input.TextArea aria-label={t('assistant.addDiff')} value={chat.selectedDiff} disabled={disabled}
                  autoSize={{ minRows: 2, maxRows: 5 }} onChange={event => chat.setSelectedDiff(event.target.value)} />
              </details>
            )}
            <AssistantInput
              onSend={chat.send}
              onStop={chat.isTyping ? chat.stop : undefined}
              disabled={disabled}
              draft={chat.draft}
              onDraftChange={chat.setDraft}
              modelSelect={<AssistantModelSelect chat={chat} disabled={disabled} isGate={!!page.gateId} />}
            />
          </footer>
        </>
      )}
      <Modal destroyOnHidden open={canClear && confirmId === chat.id} title={t('assistant.confirmClear')}
        onCancel={() => setConfirmId(null)} footer={[
          <Button key="cancel" data-testid={TESTIDS.assistant.clearCancel} onClick={() => setConfirmId(null)}>
            {t('common.cancel')}
          </Button>,
          <Button key="clear" danger type="primary" data-testid={TESTIDS.assistant.clearConfirm} onClick={() => {
            if (confirmId) void chat.clear(confirmId);
            setConfirmId(null);
            setContextOpen(false);
          }}>{t('assistant.clear')}</Button>,
        ]}>
        {t('assistant.clearHelp')}
      </Modal>
    </AssistantSidebar>
  );
}
