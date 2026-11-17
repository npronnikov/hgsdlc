// Слитный сьют: 3 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { describe, it, expect, vi, beforeEach } from 'vitest';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { TESTIDS } from '@shared/index';
import { AssistantConversationBar } from './AssistantConversationBar';
import { derivePageContext } from '../model';
import type { ChatMessage, ConversationSummary } from '../model';
import { AssistantMessageList } from './AssistantMessageList';
import { setChatNoneContext, threadKey } from '../hooks/assistantThreadStore';
import { useAssistantChat, useAssistantMode, useAssistantPageContext, useConversationProposals, useRunGateRows } from '../hooks';
import type { AssistantContext, GateRow, UseAssistantChat } from '../hooks';
import { AssistantWindow } from './AssistantWindow';
import { AssistantOverlay } from './AssistantOverlay';

// Канонический мок-харнесс assistant-ui: '../hooks' — importActual-spread
// (isGateOpenForChat и остальные экспорты барреля остаются настоящими),
// перегружаются только 5 хуков, которые мокал исходный AssistantWindow-сьют,
// плюс SSE-хук оверлея (network-free монтирование AssistantOverlay).
vi.mock('../hooks', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../hooks')>()),
  useAssistantMode: vi.fn(),
  useAssistantPageContext: vi.fn(),
  useAssistantChat: vi.fn(),
  useRunGateRows: vi.fn(),
  useConversationProposals: vi.fn(),
  useAssistantProposalEvents: vi.fn(),
}));

// Прогрев каталога моделей при монтировании оверлея не должен ходить в сеть;
// остальной модуль кэша (читают реальные хуки) остаётся настоящим.
vi.mock('../model/chatModelsCache', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../model/chatModelsCache')>()),
  prefetchChatModels: vi.fn(() => Promise.resolve(null)),
}));

describe('AssistantConversationBar.test', () => {
const onScopeChange = vi.fn();
const onSelect = vi.fn();

function renderBar(opts: { conversations?: { id: string; title: string }[]; loading?: boolean; scope?: 'context' | 'all' } = {}): void {
  const { conversations = [], loading = false, scope = 'context' } = opts;
  render(
    <AssistantConversationBar
      conversations={conversations.map((c) => ({
        id: c.id,
        title: c.title,
        kind: 'ASSISTANT',
        context_key: null,
        updated_at: '2026-08-20T00:00:00Z',
      }))}
      activeId={null}
      loading={loading}
      disabled={false}
      onSelect={onSelect}
      onNew={vi.fn()}
      scope={scope}
      onScopeChange={onScopeChange}
    />,
  );
}

function openDropdown(): void {
  fireEvent.mouseDown(document.querySelector('.ant-select-selector')!);
}

beforeEach(() => {
  vi.clearAllMocks();
});

describe('AssistantConversationBar scope selector', () => {
  it('stays interactive while the list is refetching', () => {
    renderBar({ loading: true });
    expect(screen.getByRole('combobox')).toBeEnabled();
    openDropdown();
    const toggle = screen.getByTestId(TESTIDS.assistant.scopeToggle);
    expect(toggle).toBeEnabled();
    fireEvent.click(toggle);
    expect(onScopeChange).toHaveBeenCalledWith('all');
  });

  it('hints about pre-upgrade chats in the context empty state', () => {
    renderBar({ scope: 'context' });
    openDropdown();
    expect(screen.getByText('No chats for this screen')).toBeInTheDocument();
    expect(
      screen.getByText('Chats created before the update are not tied to a screen — switch to "Show all chats" below'),
    ).toBeInTheDocument();
  });

  it('keeps the all-scope empty state hint-free', () => {
    renderBar({ scope: 'all' });
    openDropdown();
    expect(screen.getByText('No conversations')).toBeInTheDocument();
    expect(screen.queryByText(/before the update/)).toBeNull();
  });

  it('still selects a chat once the dropdown is open', () => {
    renderBar({ conversations: [{ id: 'c1', title: 'Chat one' }] });
    openDropdown();
    fireEvent.click(screen.getByText('Chat one'));
    expect(onSelect).toHaveBeenCalledWith('c1');
  });
});
});

describe('AssistantMessageList.test', () => {
if (!window.HTMLElement.prototype.scrollIntoView) {
  window.HTMLElement.prototype.scrollIntoView = (): void => {};
}

const message = (
  id: string,
  role: ChatMessage['role'],
  text: string,
): ChatMessage => ({ id, role, text });

function renderList(messages: ChatMessage[]) {
  return render(
    <AssistantMessageList
      messages={messages}
      isTyping={false}
      error={null}
      activeThreadKey="chat:c1"
    />,
  );
}

describe('AssistantMessageList Markdown rendering', () => {
  it('keeps Markdown syntax literal in user messages', () => {
    renderList([message('u1', 'user', '**literal**\n# not a heading')]);

    const bubble = screen.getByTestId(TESTIDS.assistant.bubble('user'));
    expect(bubble).toHaveTextContent('**literal** # not a heading');
    expect(within(bubble).queryByRole('heading')).toBeNull();
    expect(bubble.querySelector('strong')).toBeNull();
  });

  it('renders assistant replies as GitHub-Flavored Markdown', () => {
    renderList([message('a1', 'assistant', [
      '## Result',
      '',
      'Use **bold** and `inline` code.',
      '',
      '- first',
      '- second',
      '',
      '| Name | Value |',
      '| --- | --- |',
      '| status | ready |',
      '',
      '```ts',
      'const ready = true;',
      '```',
      '',
      '[Documentation](https://example.com/docs)',
    ].join('\n'))]);

    const bubble = screen.getByTestId(TESTIDS.assistant.bubble('assistant'));
    expect(bubble.querySelector('.assistant-message-markdown')).toBeInTheDocument();
    expect(within(bubble).getByRole('heading', { level: 2, name: 'Result' })).toBeInTheDocument();
    expect(bubble.querySelector('strong')).toHaveTextContent('bold');
    expect(bubble.querySelector('code')).toHaveTextContent('inline');
    expect(within(bubble).getAllByRole('listitem')).toHaveLength(2);
    expect(within(bubble).getByRole('table')).toBeInTheDocument();
    expect(bubble.querySelector('pre code')).toHaveTextContent('const ready = true;');
    expect(within(bubble).getByRole('link', { name: 'Documentation' })).toHaveAttribute(
      'target',
      '_blank',
    );
    expect(within(bubble).getByRole('link', { name: 'Documentation' })).toHaveAttribute(
      'rel',
      'noreferrer',
    );
  });

  it('does not interpret raw HTML from assistant content', () => {
    renderList([message('a1', 'assistant', '<img src=x onerror="alert(1)">')]);

    const bubble = screen.getByTestId(TESTIDS.assistant.bubble('assistant'));
    expect(within(bubble).queryByRole('img')).toBeNull();
    expect(bubble).toHaveTextContent('<img src=x onerror="alert(1)">');
  });

  it('updates safely while a Markdown reply is streaming', () => {
    const view = renderList([message('a1', 'assistant', '**partial')]);
    expect(screen.getByTestId(TESTIDS.assistant.bubble('assistant'))).toHaveTextContent('**partial');

    view.rerender(
      <AssistantMessageList
        messages={[message('a1', 'assistant', '**complete**')]}
        isTyping
        error={null}
        activeThreadKey="chat:c1"
      />,
    );

    expect(
      screen.getByTestId(TESTIDS.assistant.bubble('assistant')).querySelector('strong'),
    ).toHaveTextContent('complete');
  });
});
});

describe('AssistantWindow.test', () => {
const conv = (id: string, title: string): ConversationSummary => ({
  id,
  title,
  kind: 'ASSISTANT',
  context_key: 'run:r1',
  updated_at: '2026-08-20T00:00:00Z',
});

const row = (gateId: string, status: string): GateRow => ({
  gateId,
  label: `gate-${gateId}`,
  status,
  conversationId: null,
});

const modeCtx: AssistantContext = {
  mode: 'chat',
  gateId: null,
  runId: 'r1',
  resolving: false,
  gateTab: true,
  currentGateId: 'g1',
};

function chatMock(conversations: ConversationSummary[], selectConversation: (id: string) => void): UseAssistantChat {
  return {
    messages: [],
    isTyping: false,
    error: null,
    send: vi.fn(),
    clear: vi.fn(),
    draft: '',
    setDraft: vi.fn(),
    model: '',
    session: '',
    modelOptions: [],
    sessionOptions: [],
    setModel: vi.fn(),
    setSession: vi.fn(),
    selectorsReady: false,
    contextHint: '',
    conversations,
    activeConversationId: null,
    conversationsLoading: false,
    hasMoreConversations: false,
    loadingMoreConversations: false,
    loadMoreConversations: vi.fn(),
    hasMoreMessages: false,
    loadingMoreMessages: false,
    loadMoreMessages: vi.fn(),
    ready: true,
    selectConversation,
    newChat: vi.fn(),
    renameConversation: vi.fn(),
    activeThreadKey: 'chat:none@run:r1',
  };
}

interface SetupOpts {
  rows?: GateRow[];
  selectedGateId?: string | null;
  conversations?: ConversationSummary[];
}

function setup(opts: SetupOpts = {}) {
  const selectGate = vi.fn();
  const selectConversation = vi.fn();
  const chat = chatMock(opts.conversations ?? [], selectConversation);
  vi.mocked(useAssistantMode).mockReturnValue(modeCtx);
  vi.mocked(useAssistantPageContext).mockReturnValue(derivePageContext('/run-console', '?runId=r1'));
  vi.mocked(useRunGateRows).mockReturnValue({
    rows: opts.rows ?? [],
    selectedGateId: opts.selectedGateId ?? null,
    selectGate,
  });
  vi.mocked(useConversationProposals).mockReturnValue({ pending: [], decidingId: null, decide: vi.fn() });
  vi.mocked(useAssistantChat).mockReturnValue(chat);
  const view = render(<AssistantWindow onClose={vi.fn()} />);
  return { selectGate, selectConversation, chat, view };
}

const openDropdown = (): void => {
  fireEvent.mouseDown(document.querySelector('.ant-select-selector')!);
};

beforeEach(() => {
  vi.clearAllMocks();
  localStorage.clear();
  sessionStorage.clear();
  setChatNoneContext(null);
});

describe('AssistantWindow composition', () => {
  it('routes the panel to the gate engine when a gate row is selected', () => {
    setup({ rows: [row('g1', 'awaiting_assignee_decision')], selectedGateId: 'g1' });
    const args = vi.mocked(useAssistantChat).mock.calls.at(-1)?.[0];
    expect(args).toMatchObject({ mode: 'gate', gateId: 'g1', listEnabled: true });
  });

  it('shows the read-only banner and disables the input when the selected gate closed', () => {
    setup({ rows: [row('g9', 'completed')], selectedGateId: 'g9' });
    expect(screen.getByTestId(TESTIDS.assistant.readOnly)).toBeInTheDocument();
    expect(screen.getByTestId(TESTIDS.assistant.input)).toBeDisabled();
  });

  it('keeps the input live for an open gate row', () => {
    setup({ rows: [row('g1', 'awaiting_assignee_decision')], selectedGateId: 'g1' });
    expect(screen.queryByTestId(TESTIDS.assistant.readOnly)).toBeNull();
    expect(screen.getByTestId(TESTIDS.assistant.input)).toBeEnabled();
  });

  it('deselects the gate row and switches back to chat when a conversation is picked', () => {
    const { selectGate, selectConversation } = setup({
      rows: [row('g1', 'awaiting_assignee_decision')],
      selectedGateId: 'g1',
      conversations: [conv('c1', 'Chat one')],
    });
    openDropdown();
    fireEvent.click(screen.getByText('Chat one'));
    expect(selectGate).toHaveBeenCalledWith(null);
    expect(selectConversation).toHaveBeenCalledWith('c1');
  });

  it('restores the persisted scope after the window is closed and reopened', () => {
    const first = setup();
    expect(vi.mocked(useAssistantChat).mock.calls.at(-1)?.[0]).toMatchObject({ scope: 'context' });
    openDropdown();
    fireEvent.click(screen.getByTestId(TESTIDS.assistant.scopeToggle));
    first.view.unmount();

    setup();
    expect(vi.mocked(useAssistantChat).mock.calls.at(-1)?.[0]).toMatchObject({ scope: 'all' });
  });

  it('namespaces the empty-panel draft key by the page context', () => {
    const { view } = setup();
    expect(threadKey('chat', null, null)).toBe('chat:none@run:r1');

    vi.mocked(useAssistantPageContext).mockReturnValue(derivePageContext('/flows/f-1', ''));
    view.rerender(<AssistantWindow onClose={vi.fn()} />);
    expect(threadKey('chat', null, null)).toBe('chat:none@flow-editor:f-1');
  });
});
});

describe('AssistantOverlay launcher', () => {
  it('composes a big robot with a smaller chat bubble badge and the periodic shake', () => {
    render(<AssistantOverlay />);
    const launcher = screen.getByTestId(TESTIDS.assistant.launcher);
    // Диалоговая иконка — «облачко»-комментарий меньше робота; тряска описана в
    // CSS (зацикленные keyframes с паузой), класс — контракт, что она включена.
    // Открытие окна по клику покрывает e2e (AssistantConsole.open).
    expect(launcher.querySelector('.assistant-launcher-robot')).toBeInTheDocument();
    expect(launcher.querySelector('.assistant-launcher-chat')).toHaveClass('anticon-comment');
    expect(launcher).toHaveClass('assistant-launcher-shake');
  });
});
