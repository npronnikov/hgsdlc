import { Button, Input, Popconfirm, Spin } from 'antd';
import { DeleteOutlined, LoadingOutlined, PlusOutlined, QuestionCircleOutlined, SearchOutlined } from '@ant-design/icons';
import { useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useRepoChatSearch } from '../hooks';
import { chatDisplayTitle, chatTimeLabel, filterChats, groupChatsByDay, type RepoChat } from '../model';

export interface RepoChatSidebarProps {
  chats: RepoChat[];
  loading: boolean;
  error: boolean;
  activeChatId?: string;
  projectNames: Record<string, string>;
  onNew: () => void;
  onOpen: (chatId: string) => void;
  onDelete: (chatId: string) => void;
  onRetry: () => void;
}

export function RepoChatSidebar({
  chats, loading, error, activeChatId, projectNames, onNew, onOpen, onDelete, onRetry,
}: RepoChatSidebarProps): JSX.Element {
  const { t, i18n } = useTranslation();
  const locale = i18n.resolvedLanguage || i18n.language || 'ru';
  const [query, setQuery] = useState('');
  const { matches: contentMatches, searching: searchPending } = useRepoChatSearch(query);
  const visible = useMemo(
    () => {
      const recentIds = new Set(chats.map((chat) => chat.id));
      const all = [...chats, ...contentMatches.filter((chat) => !recentIds.has(chat.id))];
      return filterChats(all, query, projectNames, t('repoChat.untitled'), new Set(contentMatches.map((chat) => chat.id)));
    },
    [chats, query, projectNames, t, contentMatches],
  );
  const groups = useMemo(() => groupChatsByDay(visible), [visible]);
  const searching = query.trim().length > 0;

  return (
    <aside className="repo-chat-sidebar" aria-label={t('repoChat.sidebarTitle')}>
      <Button block icon={<PlusOutlined />} onClick={onNew} className="repo-chat-new">
        {t('repoChat.newChat')}
      </Button>
      <Input
        allowClear
        prefix={<SearchOutlined aria-hidden />}
        className="repo-chat-search"
        placeholder={t('repoChat.searchPlaceholder')}
        aria-label={t('repoChat.searchLabel')}
        value={query}
        onChange={(event) => setQuery(event.target.value)}
      />
      <div className="repo-chat-sidebar-count">{t('repoChat.chatCount', { count: visible.length })}</div>
      {(searchPending || (loading && chats.length === 0)) && <Spin size="small" />}
      {error && (
        <Button type="link" size="small" onClick={onRetry}>{t('repoChat.loadError')}</Button>
      )}
      {!loading && !error && !searchPending && visible.length === 0 && (
        <div className="repo-chat-sidebar-empty">{searching ? t('repoChat.noSearchResults') : t('repoChat.noChats')}</div>
      )}
      <nav className="repo-chat-history">
        {groups.map((group) => (
          <section key={group.bucket} className="repo-chat-history-group">
            <h3>{t(`repoChat.buckets.${group.bucket}`)}</h3>
            {group.chats.map((chat) => {
              const title = chatDisplayTitle(chat.title, t('repoChat.untitled'));
              return (
                <div
                  key={chat.id}
                  className={`repo-chat-history-item${chat.id === activeChatId ? ' is-active' : ''}`}
                >
                  <button type="button" className="repo-chat-history-open" title={title} onClick={() => onOpen(chat.id)}>
                    <span className="repo-chat-history-title">
                      {chat.awaiting_answer ? (
                        <QuestionCircleOutlined className="repo-chat-history-ask" aria-label={t('repoChat.awaitingAnswer')} />
                      ) : chat.turn_active && (
                        <LoadingOutlined className="repo-chat-history-busy" aria-label={t('repoChat.turnActive')} />
                      )}
                      {title}
                    </span>
                    <span className="repo-chat-history-meta">
                      <span className="repo-chat-history-project">
                        {projectNames[chat.project_id] ?? chat.repository_alias}
                      </span>
                      <span>{chatTimeLabel(chat.updated_at ?? chat.created_at, group.bucket, locale)}</span>
                    </span>
                  </button>
                  <Popconfirm
                    title={t('repoChat.deleteConfirm')}
                    okText={t('repoChat.delete')}
                    cancelText={t('common.cancel')}
                    onConfirm={() => onDelete(chat.id)}
                  >
                    <Button
                      type="text"
                      size="small"
                      className="repo-chat-history-delete"
                      icon={<DeleteOutlined />}
                      aria-label={t('repoChat.deleteNamed', { name: title })}
                    />
                  </Popconfirm>
                </div>
              );
            })}
          </section>
        ))}
      </nav>
    </aside>
  );
}
