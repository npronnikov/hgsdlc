import { fireEvent, render, screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { TESTIDS } from '@shared/index';
import type { ConversationSummary } from '../model';
import { derivePageContext } from '../model';
import { setChatNoneContext, threadKey } from '../hooks/assistantThreadStore';

vi.mock('../hooks', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../hooks')>()),
  useAssistantMode: vi.fn(),
  useAssistantPageContext: vi.fn(),
  useAssistantChat: vi.fn(),
  useRunGateRows: vi.fn(),
  useConversationProposals: vi.fn(),
}));

import {
  useAssistantChat,
  useAssistantMode,
  useAssistantPageContext,
  useConversationProposals,
  useRunGateRows,
} from '../hooks';
import type { AssistantContext, GateRow, UseAssistantChat } from '../hooks';
import { AssistantWindow } from './AssistantWindow';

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
