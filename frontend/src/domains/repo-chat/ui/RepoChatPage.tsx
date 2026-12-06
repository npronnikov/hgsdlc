/**
 * RepoChatPage — чат с агентом по репозиторию (/agent, /agent/:chatId). Агент работает в
 * песочнице AI-ноды над отдельной рабочей копией; изменения забираются патчем.
 */

import { useEffect, useMemo, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { useLocation, useNavigate, useParams } from 'react-router-dom';
import { message as notify } from '@shared/index';
import { useChatStartData, useCreateRepoChat, useRepoChats } from '../hooks';
import { RepoChatConversation, type ChatOptions } from './RepoChatConversation';
import { RepoChatSidebar } from './RepoChatSidebar';
import { RepoChatStart, type RepoChatStartRequest } from './RepoChatStart';
import './repoChat.css';

interface LocationState {
  options?: ChatOptions;
}

export function RepoChatPage(): JSX.Element {
  const { t } = useTranslation();
  const { chatId } = useParams<{ chatId?: string }>();
  const navigate = useNavigate();
  const location = useLocation();
  const activeLocation = useRef<string | null>(location.key);
  useEffect(() => {
    activeLocation.current = location.key;
    return () => { activeLocation.current = null; };
  }, [location.key]);
  const chats = useRepoChats();
  const startData = useChatStartData();
  const { create, creating } = useCreateRepoChat();
  const options = (location.state as LocationState | null)?.options ?? null;

  const projectNames = useMemo(
    () => Object.fromEntries(startData.projects.map((project) => [project.id, project.name || project.id])),
    [startData.projects],
  );

  const start = async (request: RepoChatStartRequest): Promise<void> => {
    const chat = await create({
      project_id: request.projectId,
      repository_alias: request.repositoryAlias,
      base_branch: request.baseBranch,
      title: request.message,
      initial_message: { message: request.message, mode: request.mode, model: request.model },
    });
    if (!chat) return;
    chats.reload();
    if (activeLocation.current !== location.key) return;
    navigate(`/agent/${chat.id}`, {
      state: { options: { mode: request.mode, model: request.model } },
    });
  };

  const remove = async (id: string): Promise<void> => {
    try {
      await chats.remove(id);
      if (id === chatId) navigate('/agent');
    } catch (error) {
      notify.errorFrom(error, t('repoChat.errors.delete'));
    }
  };

  return (
    <div className="repo-chat-page">
      <RepoChatSidebar
        chats={chats.chats}
        loading={chats.loading}
        error={chats.error}
        activeChatId={chatId}
        projectNames={projectNames}
        onNew={() => navigate('/agent')}
        onOpen={(id) => navigate(`/agent/${id}`)}
        onDelete={(id) => void remove(id)}
        onRetry={chats.reload}
      />
      <main className="repo-chat-main">
        {chatId ? (
          <RepoChatConversation
            key={chatId}
            chatId={chatId}
            models={startData.models}
            defaultModelId={startData.defaultModelId}
            options={options}
            onTurnFinished={chats.reload}
          />
        ) : (
          <RepoChatStart
            key={location.key}
            projects={startData.projects}
            models={startData.models}
            defaultModelId={startData.defaultModelId}
            loading={startData.loading}
            creating={creating}
            onStart={(request) => void start(request)}
          />
        )}
      </main>
    </div>
  );
}
