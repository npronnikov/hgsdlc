import { Alert, Badge, Button, Spin, Tag } from 'antd';
import type { TextAreaRef } from 'antd/es/input/TextArea';
import { BranchesOutlined, DiffOutlined, LoadingOutlined, ToolOutlined } from '@ant-design/icons';
import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { MarkdownPreview } from '@shared/index';
import { useRepoChatChanges, useRepoChatConversation } from '../hooks';
import { chatDisplayTitle, type LiveTurn, type RepoChatMode, type RepoChatModel } from '../model';
import { RepoChatChangesPanel } from './RepoChatChangesPanel';
import { RepoChatComposer } from './RepoChatComposer';
import { RepoChatQuestionCard } from './RepoChatQuestionCard';

export interface ChatOptions {
  mode: RepoChatMode;
  model?: string;
}

export interface RepoChatConversationProps {
  chatId: string;
  models: RepoChatModel[];
  defaultModelId: string | null;
  options: ChatOptions | null;
  onTurnFinished: () => void;
}

function ToolCalls({ turn }: { turn: LiveTurn }): JSX.Element | null {
  if (turn.toolCalls.length === 0) return null;
  return (
    <div className="repo-chat-tools">
      {turn.toolCalls.map((call) => (
        <Tag key={call.id} icon={call.status === 'completed' ? <ToolOutlined /> : <LoadingOutlined />}>
          {call.title}
        </Tag>
      ))}
    </div>
  );
}

/** Открытый чат: подготовка песочницы, переписка со стримингом, изменения и патч. */
export function RepoChatConversation({
  chatId, models, defaultModelId, options, onTurnFinished,
}: RepoChatConversationProps): JSX.Element {
  const { t } = useTranslation();
  const conversation = useRepoChatConversation(chatId);
  const {
    chat, messages, liveTurn, pendingUserMessage, streaming, send, stop, answerQuestion, turnRevision,
  } = conversation;
  const ready = chat?.status === 'ready';
  const changes = useRepoChatChanges(chatId, ready, turnRevision, chat?.repository_alias);
  const [text, setText] = useState('');
  const [model, setModel] = useState<string | undefined>(options?.model ?? defaultModelId ?? undefined);
  const [mode, setMode] = useState<RepoChatMode>(options?.mode ?? 'edit');
  const [changesOpen, setChangesOpen] = useState(false);
  const composerRef = useRef<TextAreaRef>(null);
  const bottomRef = useRef<HTMLDivElement>(null);
  const lastRevision = useRef(turnRevision);
  const modelChosen = useRef(false);

  // модель по умолчанию подставляется, пока пользователь не выбрал сам (в том числе «без модели»)
  useEffect(() => {
    if (!modelChosen.current && !model && defaultModelId) setModel(defaultModelId);
  }, [defaultModelId, model]);

  const chooseModel = (next: string | undefined): void => {
    modelChosen.current = true;
    setModel(next);
  };

  useEffect(() => {
    if (turnRevision !== lastRevision.current) {
      lastRevision.current = turnRevision;
      onTurnFinished();
    }
  }, [onTurnFinished, turnRevision]);

  useEffect(() => {
    bottomRef.current?.scrollIntoView?.({ block: 'end' });
  }, [messages.length, liveTurn?.text, liveTurn?.toolCalls.length, pendingUserMessage]);

  const submit = (): void => {
    const value = text;
    setText('');
    // ход не запустился (чат занят, ошибка сети) — возвращаем текст, если пользователь не начал новый
    void Promise.resolve(send(value, mode, model)).then((started) => {
      if (started === false) setText((current) => current || value);
    });
  };

  if (conversation.notFound) {
    return <Alert type="error" showIcon message={t('repoChat.notFound')} />;
  }

  const blocker = !chat
    ? t('repoChat.blockers.loading')
    : chat.status === 'preparing'
      ? t('repoChat.blockers.preparing')
      : chat.status !== 'ready'
        ? t('repoChat.blockers.unavailable')
        : null;

  return (
    <div className={`repo-chat-conversation${changesOpen ? ' has-changes' : ''}`}>
      <div className="repo-chat-thread">
        <header className="repo-chat-thread-header">
          <div className="repo-chat-thread-title">
            <h2>{chat ? chatDisplayTitle(chat.title, t('repoChat.untitled')) : t('repoChat.blockers.loading')}</h2>
            {chat && (
              <span className="repo-chat-thread-meta">
                <BranchesOutlined aria-hidden /> <span className="mono">{chat.repository_alias}@{chat.base_branch}</span>
              </span>
            )}
          </div>
          <Badge count={changes.changes.length} size="small" offset={[-4, 4]}>
            <Button
              icon={<DiffOutlined />}
              disabled={!ready}
              aria-pressed={changesOpen}
              onClick={() => {
                // во время хода агент меняет файлы — при открытии панели перечитываем список
                if (!changesOpen) changes.reload();
                setChangesOpen((open) => !open);
              }}
            >
              {t('repoChat.changes.title')}
            </Button>
          </Badge>
        </header>

        <div className="repo-chat-messages" aria-live="polite">
          {chat?.status === 'preparing' && (
            <div className="repo-chat-preparing">
              <Spin size="small" /> {t('repoChat.preparing')}
            </div>
          )}
          {chat?.status === 'failed' && (
            <Alert type="error" showIcon message={t('repoChat.failed')} description={chat.error_message || undefined} />
          )}
          {chat?.status === 'closed' && <Alert type="info" showIcon message={t('repoChat.closed')} />}
          {messages.map((item) => (
            <div key={item.id} className={`repo-chat-message is-${item.role}${item.error ? ' is-error' : ''}`}>
              {item.role === 'user' ? (
                <div className="repo-chat-bubble">
                  {item.content}
                </div>
              ) : (
                <MarkdownPreview markdown={item.content} className="repo-chat-markdown" />
              )}
            </div>
          ))}
          {pendingUserMessage && (
            <div className="repo-chat-message is-user">
              <div className="repo-chat-bubble">{pendingUserMessage}</div>
            </div>
          )}
          {liveTurn && (
            <div className="repo-chat-message is-agent is-live">
              <ToolCalls turn={liveTurn} />
              {liveTurn.text && (
                <MarkdownPreview markdown={liveTurn.text} className="repo-chat-markdown" />
              )}
              {liveTurn.error && <Alert type="error" showIcon message={liveTurn.error.message || liveTurn.error.code} />}
              {liveTurn.question && (
                <RepoChatQuestionCard key={liveTurn.question.id} question={liveTurn.question} onAnswer={answerQuestion} />
              )}
              {streaming && !liveTurn.finished && !liveTurn.question && (
                <div className="repo-chat-turn-note" role="status">
                  <Spin size="small" /> {t('repoChat.turnActive')}
                  <div>{t('repoChat.turnContinues')}</div>
                </div>
              )}
            </div>
          )}
          <div ref={bottomRef} />
        </div>

        <RepoChatComposer
          ref={composerRef}
          value={text}
          onChange={setText}
          onSend={submit}
          onStop={stop}
          mode={mode}
          onModeChange={setMode}
          model={model}
          onModelChange={chooseModel}
          models={models}
          streaming={streaming}
          blocker={blocker}
        />
      </div>
      {changesOpen && ready && (
        <RepoChatChangesPanel changes={changes} onClose={() => setChangesOpen(false)} />
      )}
    </div>
  );
}
