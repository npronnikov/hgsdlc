import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import i18next from 'i18next';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { RepoChat } from '../model';
import { RepoChatPage } from './RepoChatPage';

const tr = (key: string, options?: Record<string, unknown>): string => i18next.t(key, options) as string;

const readyChat: RepoChat = {
  id: 'chat-1', project_id: 'p1', repository_alias: 'main', base_branch: 'main', base_head_sha: 'abc',
  status: 'ready', error_message: null, title: 'Почини логин', created_at: null, updated_at: new Date().toISOString(),
  turn_active: false, awaiting_answer: false,
};

const hoisted = vi.hoisted(() => ({
  create: vi.fn(),
  send: vi.fn(async () => true),
  answerQuestion: vi.fn(async () => true),
  liveTurn: null as unknown,
  conversationChat: null as unknown,
  chats: [] as unknown[],
}));

vi.mock('../hooks', () => ({
  useRepoBranches: () => ({ branches: ['develop', 'release'], defaultBranch: 'develop', loading: false }),
  useRepoChatSearch: () => ({ matches: [], searching: false }),
  useRepoChats: () => ({ chats: hoisted.chats, loading: false, error: false, reload: vi.fn(), remove: vi.fn() }),
  useChatStartData: () => ({
    projects: [{ id: 'p1', name: 'Learning platform', status: 'active', scm_provider_id: 's1',
      repositories: [{ alias: 'main', default_branch: 'develop' }] }],
    models: [{ model_id: 'm1', name: 'Opus', description: null }],
    defaultModelId: 'm1',
    loading: false,
  }),
  useCreateRepoChat: () => ({ create: hoisted.create, creating: false }),
  useRepoChatConversation: () => ({
    chat: hoisted.conversationChat,
    notFound: false,
    messages: [],
    pendingUserMessage: null,
    liveTurn: hoisted.liveTurn,
    streaming: Boolean(hoisted.liveTurn),
    send: hoisted.send,
    stop: vi.fn(),
    answerQuestion: hoisted.answerQuestion,
    turnRevision: 0,
  }),
  useRepoChatChanges: () => ({
    changes: [], loading: false, selectedPath: null, diff: null, diffLoading: false,
    select: vi.fn(), reload: vi.fn(), downloadPatch: vi.fn(), downloading: false,
  }),
}));

function renderAt(path: string): void {
  render(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route path="/agent" element={<RepoChatPage />} />
        <Route path="/agent/:chatId" element={<RepoChatPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

function composer(): HTMLElement {
  return screen.getByRole('textbox', { name: tr('repoChat.inputLabel') });
}

describe('RepoChatPage', () => {
  it('marks chats whose agent turn is still running', () => {
    hoisted.chats = [{ ...readyChat, turn_active: true }];
    renderAt('/agent');
    expect(screen.getByLabelText(tr('repoChat.turnActive'))).toBeInTheDocument();
  });

  beforeEach(async () => {
    await i18next.changeLanguage('ru');
    hoisted.create.mockReset();
    hoisted.send.mockClear();
    hoisted.chats = [];
    hoisted.conversationChat = readyChat;
    hoisted.liveTurn = null;
    hoisted.answerQuestion.mockClear();
  });

  it('shows running progress alongside the restored partial reply', () => {
    hoisted.liveTurn = { text: 'Часть ответа', toolCalls: [], finished: false, error: null, question: null };
    renderAt('/agent/chat-1');
    expect(screen.getByText('Часть ответа')).toBeInTheDocument();
    expect(screen.getByRole('status')).toHaveTextContent(tr('repoChat.turnActive'));
    expect(screen.getByText(tr('repoChat.turnContinues'))).toBeInTheDocument();
  });

  it('shows the agent question and sends the chosen and custom answers', async () => {
    hoisted.liveTurn = {
      text: 'Уточню.', toolCalls: [], finished: false, error: null,
      question: { id: 'q1', questions: [
        { header: 'Тесты', question: 'Где хранить тесты?', multi_select: false,
          options: [{ label: 'tests/', description: 'Отдельный каталог' }, { label: 'Рядом', description: null }] },
        { header: null, question: 'Что ещё проверить?', multi_select: true,
          options: [{ label: 'Ошибки', description: null }, { label: 'Граничные', description: null }] },
      ] },
    };
    renderAt('/agent/chat-1');
    expect(screen.queryByText(tr('repoChat.turnActive'))).not.toBeInTheDocument();
    expect(screen.getByText('Где хранить тесты?')).toBeInTheDocument();
    const submit = screen.getByRole('button', { name: tr('repoChat.question.submit') });
    expect(submit).toBeDisabled();

    fireEvent.click(screen.getByText('tests/'));
    expect(submit).toBeEnabled(); // можно ответить не на все вопросы
    fireEvent.click(screen.getByText('Граничные'));
    fireEvent.change(screen.getByLabelText(tr('repoChat.question.customFor', { index: 2 })), { target: { value: 'таймауты' } });
    fireEvent.click(submit);

    await waitFor(() => expect(hoisted.answerQuestion).toHaveBeenCalledWith('q1', { 0: 'tests/', 1: 'Граничные, таймауты' }));
  });

  it('lets the user skip an agent question', async () => {
    hoisted.liveTurn = {
      text: '', toolCalls: [], finished: false, error: null,
      question: { id: 'q2', questions: [{ header: null, question: 'Продолжить?', multi_select: false, options: [] }] },
    };
    renderAt('/agent/chat-1');
    fireEvent.click(screen.getByRole('button', { name: tr('repoChat.question.skip') }));
    await waitFor(() => expect(hoisted.answerQuestion).toHaveBeenCalledWith('q2', null));
  });

  it('marks chats waiting for an answer in the sidebar', () => {
    hoisted.chats = [{ ...readyChat, turn_active: true, awaiting_answer: true }];
    renderAt('/agent');
    expect(screen.getByLabelText(tr('repoChat.awaitingAnswer'))).toBeInTheDocument();
  });

  it('fills the composer from a quick-start card', () => {
    renderAt('/agent');
    fireEvent.click(screen.getByRole('button', { name: new RegExp(tr('repoChat.prompts.tests.title')) }));
    expect(composer()).toHaveValue(tr('repoChat.prompts.tests.text'));
  });

  it('creates a chat on Enter and sends the first message with the creation request', async () => {
    hoisted.create.mockResolvedValue(readyChat);
    renderAt('/agent');
    fireEvent.change(composer(), { target: { value: 'Почини логин' } });
    fireEvent.keyDown(composer(), { key: 'Enter', shiftKey: true });
    expect(hoisted.create).not.toHaveBeenCalled();

    fireEvent.keyDown(composer(), { key: 'Enter' });

    await waitFor(() => expect(hoisted.create).toHaveBeenCalledWith({
      project_id: 'p1', repository_alias: 'main', base_branch: 'develop', title: 'Почини логин',
      initial_message: { message: 'Почини логин', mode: 'edit', model: 'm1' },
    }));
    await screen.findByRole('heading', { name: 'Почини логин' });
    expect(hoisted.send).not.toHaveBeenCalled();
  });

  it('keeps the new chat open when a previous creation request finishes', async () => {
    let finish!: (chat: RepoChat) => void;
    hoisted.create.mockImplementation(() => new Promise<RepoChat>((resolve) => { finish = resolve; }));
    renderAt('/agent');
    fireEvent.change(composer(), { target: { value: 'Первое задание' } });
    fireEvent.keyDown(composer(), { key: 'Enter' });
    fireEvent.click(screen.getByRole('button', { name: new RegExp(tr('repoChat.newChat')) }));
    expect(composer()).toHaveValue('');
    fireEvent.change(composer(), { target: { value: 'Второе задание' } });
    await act(async () => finish(readyChat));
    expect(composer()).toHaveValue('Второе задание');
    expect(hoisted.send).not.toHaveBeenCalled();
  });

  it('keeps the first message in the composer if creation fails', async () => {
    hoisted.create.mockResolvedValue(null);
    renderAt('/agent');
    fireEvent.change(composer(), { target: { value: 'Сохрани мой запрос' } });
    fireEvent.keyDown(composer(), { key: 'Enter' });
    await waitFor(() => expect(hoisted.create).toHaveBeenCalledTimes(1));
    expect(composer()).toHaveValue('Сохрани мой запрос');
  });

  it('sends in edit mode by default with a custom base branch', async () => {
    hoisted.create.mockResolvedValue(readyChat);
    renderAt('/agent');
    fireEvent.change(screen.getByRole('combobox', { name: tr('repoChat.branch') }), { target: { value: 'release' } });
    fireEvent.change(composer(), { target: { value: 'Добавь тест' } });
    fireEvent.click(screen.getByRole('button', { name: tr('repoChat.send') }));

    await waitFor(() => expect(hoisted.create).toHaveBeenCalledWith(
      expect.objectContaining({ base_branch: 'release', initial_message: { message: 'Добавь тест', mode: 'edit', model: 'm1' } })));
  });

  it('sends in plan mode when the user picks it', async () => {
    renderAt('/agent/chat-1');
    fireEvent.click(screen.getByText(tr('repoChat.modes.plan')));
    fireEvent.change(composer(), { target: { value: 'Объясни архитектуру' } });
    fireEvent.keyDown(composer(), { key: 'Enter' });
    await waitFor(() => expect(hoisted.send).toHaveBeenCalledWith('Объясни архитектуру', 'plan', 'm1'));
  });

  it('does not send while the working copy is being prepared', () => {
    hoisted.conversationChat = { ...readyChat, status: 'preparing' };
    renderAt('/agent/chat-1');
    expect(screen.getByText(tr('repoChat.preparing'))).toBeInTheDocument();
    fireEvent.change(composer(), { target: { value: 'Привет' } });
    fireEvent.keyDown(composer(), { key: 'Enter' });
    expect(hoisted.send).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: tr('repoChat.send') })).toBeDisabled();
  });

  it('lists the user chats grouped by day', () => {
    hoisted.chats = [readyChat];
    renderAt('/agent');
    expect(screen.getByText(tr('repoChat.buckets.today'))).toBeInTheDocument();
    expect(screen.getByTitle('Почини логин')).toBeInTheDocument();
    expect(screen.queryByLabelText(tr('repoChat.turnActive'))).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: tr('repoChat.deleteNamed', { name: 'Почини логин' }) })).toBeInTheDocument();
  });

  it('filters the chat list by the search query', () => {
    hoisted.chats = [readyChat];
    renderAt('/agent');
    const search = screen.getByRole('textbox', { name: tr('repoChat.searchLabel') });
    fireEvent.change(search, { target: { value: 'логин' } });
    expect(screen.getByTitle('Почини логин')).toBeInTheDocument();
    fireEvent.change(search, { target: { value: 'нет такого' } });
    expect(screen.queryByTitle('Почини логин')).not.toBeInTheDocument();
    expect(screen.getByText(tr('repoChat.noSearchResults'))).toBeInTheDocument();
  });
});
