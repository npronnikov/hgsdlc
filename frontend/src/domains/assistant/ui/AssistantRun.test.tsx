import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, useSearchParams } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';
import { TESTIDS } from '@shared/index';
import {
  askGate, createConversation, fetchAssistantCapabilities, fetchAssistantChatModelCatalog,
  fetchAssistantChatModels, fetchConversationMessages, fetchCurrentGateId, fetchGateChat, fetchGateChatModels, fetchProposals,
  fetchRunGates, listConversations, streamAssistantMessage,
} from '../api';
import { useRunAssistant } from '../hooks/useRunAssistant';
import { AssistantOverlay } from './AssistantOverlay';

vi.mock('../api', async importOriginal => ({
  ...await importOriginal<typeof import('../api')>(),
  askGate: vi.fn(),
  createConversation: vi.fn(),
  fetchAssistantCapabilities: vi.fn(),
  fetchAssistantChatModelCatalog: vi.fn(),
  fetchAssistantChatModels: vi.fn(),
  fetchCurrentGateId: vi.fn(),
  fetchConversationMessages: vi.fn(),
  fetchGateChat: vi.fn(),
  fetchGateChatModels: vi.fn(),
  fetchProposals: vi.fn(),
  fetchRunGates: vi.fn(),
  listConversations: vi.fn(),
  streamAssistantMessage: vi.fn(),
}));

interface State {
  initialView?: 'classic' | 'simple';
  gateId?: string;
  fullscreen?: boolean;
  allowed?: boolean;
  mounted?: boolean;
  session?: string;
  onAccessDenied?: () => void;
}

function Run({ gateId, allowed = true, onAccessDenied, fullscreen }: State) {
  const [params, navigate] = useSearchParams();
  const runId = params.get('runId')!;
  const view = params.get('view')!;
  const nextView = view === 'simple' ? 'classic' : 'simple';
  useRunAssistant(runId, allowed, gateId ?? null, onAccessDenied, fullscreen);
  return (
    <>
      <button onClick={() => navigate({ runId: runId === 'A' ? 'B' : 'A', view })}>switch</button>
      <button onClick={() => navigate({ runId, view: nextView })}>{nextView}</button>
    </>
  );
}

// A view change updates the actual URL without replacing the Run or the sidebar.
function Page({ mounted = true, session = 'alice', initialView = 'simple', ...state }: State) {
  return (
    <MemoryRouter initialEntries={['/run-console?runId=A&view=' + initialView]}>
      <RunEventSessionContext.Provider value={session}>
        <AssistantOverlay username={session}>{mounted && <Run {...state} />}</AssistantOverlay>
      </RunEventSessionContext.Provider>
    </MemoryRouter>
  );
}

const ids = TESTIDS.assistant;
const openChat = () => fireEvent.click(screen.getByTestId(ids.launcher));
const closeChat = () => fireEvent.click(screen.getByTestId(ids.close));
const changeView = (view: 'simple' | 'classic') => fireEvent.click(screen.getByText(view));
const input = () => screen.getByTestId(ids.input);
const ready = () => waitFor(() => expect(input()).toBeEnabled());
const write = (value: string) => fireEvent.change(input(), { target: { value } });
const send = () => fireEvent.click(screen.getByTestId(ids.send));

describe('Run assistant lifecycle', () => {
  afterEach(() => vi.restoreAllMocks());

  beforeEach(() => {
    sessionStorage.clear();
    localStorage.clear();
    vi.resetAllMocks();
    vi.mocked(fetchAssistantCapabilities).mockResolvedValue({ proposals_enabled: false });
    vi.mocked(fetchAssistantChatModelCatalog).mockResolvedValue({ available_models: [] });
    vi.mocked(fetchAssistantChatModels).mockResolvedValue({ available_models: [] });
    vi.mocked(fetchGateChatModels).mockResolvedValue({ available_models: [], available_sessions: [] });
    vi.mocked(fetchProposals).mockResolvedValue([]);
    vi.mocked(fetchRunGates).mockResolvedValue([]);
    vi.mocked(fetchGateChat).mockResolvedValue([]);
    vi.mocked(listConversations).mockResolvedValue({ items: [], nextCursor: null });
    vi.mocked(createConversation).mockResolvedValue({
      id: 'c', title: null, kind: 'ASSISTANT', context_key: 'run:A', created_at: '', updated_at: '',
    });
  });

  it('waits for Run access and starts closed in either view even with a legacy open layout', async () => {
    localStorage.setItem('hgsdlc.simple-run.layout.alice', JSON.stringify({ ratio: 0.6, hidden: false }));
    const page = render(<Page mounted={false} />);
    expect(screen.queryByTestId(ids.launcher)).toBeNull();
    page.rerender(<Page allowed={false} />);
    expect(screen.queryByTestId(ids.launcher)).toBeNull();
    page.rerender(<Page />);
    expect(screen.getByTestId(ids.launcher)).toBeVisible();
    expect(screen.queryByTestId(ids.window)).toBeNull();
    expect(screen.queryByTestId(ids.input)).toBeNull();
    changeView('classic');
    expect(screen.getByTestId(ids.launcher)).toBeVisible();
    expect(screen.queryByTestId(ids.window)).toBeNull();
    expect(listConversations).not.toHaveBeenCalled();
    expect(fetchRunGates).not.toHaveBeenCalled();
    openChat();
    await ready();
    closeChat();
    changeView('simple');
    expect(screen.getByTestId(ids.launcher)).toBeVisible();
    expect(screen.queryByTestId(ids.window)).toBeNull();
    expect(screen.queryByTestId(ids.divider)).toBeNull();
  });

  it('resizes the sidebar without replacing the page or losing the selected thread on close', async () => {
    vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockReturnValue(1414);
    const popup = vi.spyOn(window, 'open');
    vi.mocked(listConversations).mockResolvedValue({
      items: ['Latest', 'Earlier'].map((title, i) => ({
        id: 'c' + i, title, kind: 'ASSISTANT' as const, context_key: 'run:A', updated_at: '',
      })),
      nextCursor: null,
    });
    vi.mocked(fetchConversationMessages).mockResolvedValue({ items: [], nextCursor: null });
    render(<Page />);
    const pageButton = screen.getByText('switch');
    openChat();
    await ready();
    const sidebar = screen.getByRole('complementary');
    const divider = screen.getByRole('separator');
    expect(sidebar).toHaveStyle({ width: '420px' });
    expect(divider).toHaveAttribute('aria-valuenow', '70');
    expect(document.getElementById(divider.getAttribute('aria-controls')!)).toContainElement(pageButton);
    fireEvent.keyDown(divider, { key: 'ArrowLeft' });
    expect(sidebar).toHaveStyle({ width: '444px' });
    fireEvent.mouseDown(screen.getByTestId(ids.convoSelect).querySelector('.ant-select-selector')!);
    fireEvent.click(await screen.findByText('Earlier'));
    await waitFor(() => expect(fetchConversationMessages).toHaveBeenLastCalledWith('c1', expect.anything()));
    await ready();
    write('Keep this draft');
    changeView('classic');
    expect(screen.getByTestId(ids.window)).toBe(sidebar);
    expect(screen.getByTestId(ids.divider)).toBe(divider);
    expect(sidebar).toHaveStyle({ width: '444px' });
    expect(input()).toHaveValue('Keep this draft');
    expect(screen.getByTestId(ids.convoSelect)).toHaveTextContent('Earlier');
    closeChat();
    expect(screen.queryByTestId(ids.window)).toBeNull();
    expect(screen.queryByTestId(ids.divider)).toBeNull();
    await waitFor(() => expect(screen.getByTestId(ids.launcher)).toHaveFocus());
    openChat();
    await ready();
    expect(screen.getByTestId(ids.window)).toHaveStyle({ width: '444px' });
    expect(input()).toHaveValue('Keep this draft');
    expect(screen.getByTestId(ids.convoSelect)).toHaveTextContent('Earlier');
    expect(screen.getByText('switch')).toBe(pageButton);
    expect(listConversations).toHaveBeenCalledTimes(1);
    expect(createConversation).not.toHaveBeenCalled();
    expect(streamAssistantMessage).not.toHaveBeenCalled();
    expect(popup).not.toHaveBeenCalled();
  });

  it('checks standalone Gate access again before revealing previously loaded messages', async () => {
    vi.mocked(fetchGateChat).mockResolvedValue([{ id: 'm', role: 'user', text: 'Gate history' }]);
    render(<MemoryRouter initialEntries={['/human-gate?runId=A&gateId=G']}><AssistantOverlay /></MemoryRouter>);
    openChat();
    await ready();
    expect(screen.getByText('Gate history')).toBeVisible();
    closeChat();
    vi.mocked(fetchGateChatModels).mockRejectedValueOnce({ status: 403 });
    openChat();
    expect(screen.queryByText('Gate history')).toBeNull();
    await screen.findByRole('alert');
    expect(fetchGateChatModels).toHaveBeenCalledTimes(2);
    expect(screen.queryByText('Gate history')).toBeNull();
    expect(input()).toBeDisabled();
  });

  it('temporarily hides both the launcher and the active sidebar for fullscreen Gate review', async () => {
    const page = render(<Page gateId="g" fullscreen />);
    expect(screen.queryByTestId(ids.launcher)).toBeNull();
    expect(screen.queryByTestId(ids.window)).toBeNull();
    page.rerender(<Page gateId="g" />);
    openChat();
    await ready();
    write('Review draft');
    page.rerender(<Page gateId="g" fullscreen />);
    expect(screen.queryByTestId(ids.launcher)).toBeNull();
    expect(screen.queryByTestId(ids.window)).toBeNull();
    expect(screen.queryByTestId(ids.divider)).toBeNull();
    page.rerender(<Page gateId="g" />);
    await ready();
    expect(input()).toHaveValue('Review draft');
    expect(screen.getByTestId(ids.sessionSelect)).toBeVisible();
    expect(askGate).not.toHaveBeenCalled();
  });

  it('isolates pre-conversation drafts by Run and user, including a previously open sidebar', async () => {
    const page = render(<Page initialView="classic" />);
    openChat();
    await ready();
    write('A only');
    changeView('simple');
    expect(input()).toHaveValue('A only');
    fireEvent.click(screen.getByText('switch'));
    await ready();
    expect(listConversations).toHaveBeenLastCalledWith(expect.objectContaining({ contextKey: 'run:B' }));
    expect(input()).toHaveValue('');
    write('B only');
    page.rerender(<Page session="bob" />);
    expect(screen.queryByTestId(ids.window)).toBeNull();
    openChat();
    await ready();
    expect(input()).toHaveValue('');
    page.rerender(<Page session="alice" />);
    expect(screen.queryByTestId(ids.window)).toBeNull();
    openChat();
    await ready();
    expect(input()).toHaveValue('B only');
    fireEvent.click(screen.getByText('switch'));
    await ready();
    expect(input()).toHaveValue('A only');
    expect(fetchCurrentGateId).not.toHaveBeenCalled();
  });

  it('keeps an in-flight reply and a manual Run selection across Simple and Classic', async () => {
    let finish!: (value: string) => void;
    vi.mocked(askGate).mockImplementationOnce(() => new Promise(resolve => { finish = resolve; }));
    render(<Page gateId="g" />);
    openChat();
    await ready();
    write('question');
    send();
    expect(askGate).toHaveBeenCalledTimes(1);
    const signal = vi.mocked(askGate).mock.calls[0]![2]!;
    changeView('classic');
    expect(input()).toBeVisible();
    expect(input()).toBeDisabled();
    expect(screen.getByText('question')).toBeVisible();
    expect(signal.aborted).toBe(false);
    await act(async () => finish('reply'));
    expect(screen.getByText('reply')).toBeVisible();
    changeView('simple');
    await ready();
    expect(screen.getByText('reply')).toBeVisible();
    fireEvent.click(screen.getByTestId(ids.newChat));
    await ready();
    write('Run draft');
    changeView('classic');
    expect(input()).toHaveValue('Run draft');
    changeView('simple');
    expect(input()).toHaveValue('Run draft');
    expect(screen.queryByTestId(ids.sessionSelect)).toBeNull();
    expect(listConversations).toHaveBeenCalledTimes(1);
    expect(fetchCurrentGateId).not.toHaveBeenCalled();
  });

  it('keeps the Run stream when the sidebar is closed, then aborts it on denial', async () => {
    let finish!: () => void;
    vi.mocked(streamAssistantMessage).mockImplementationOnce((_id, _ctx, _signal, onEvent) =>
      new Promise(resolve => {
        finish = () => { onEvent({ type: 'message', text: 'private' }); resolve(true); };
      }));
    const page = render(<Page />);
    openChat();
    await ready();
    write('Run question');
    send();
    await waitFor(() => expect(streamAssistantMessage).toHaveBeenCalledTimes(1));
    const signal = vi.mocked(streamAssistantMessage).mock.calls[0]![2];
    closeChat();
    changeView('classic');
    expect(screen.queryByTestId(ids.input)).toBeNull();
    expect(signal.aborted).toBe(false);
    openChat();
    expect(screen.getByText('Run question')).toBeVisible();
    changeView('simple');
    page.rerender(<Page allowed={false} />);
    expect(signal.aborted).toBe(true);
    expect(screen.queryByTestId(ids.launcher)).toBeNull();
    expect(screen.queryByTestId(ids.window)).toBeNull();
    expect(screen.queryByTestId(ids.divider)).toBeNull();
    await act(async () => finish());
    page.rerender(<Page mounted={false} />);
    expect(screen.queryByText('Run question')).toBeNull();
    expect(screen.queryByText('private')).toBeNull();
    expect(screen.queryByTestId(ids.launcher)).toBeNull();
    expect(screen.queryByTestId(ids.input)).toBeNull();
    expect(listConversations).toHaveBeenCalledTimes(1);
    expect(fetchCurrentGateId).not.toHaveBeenCalled();
  });

  it('resumes Run history interrupted by Gate and drops responses to the cancelled read', async () => {
    vi.mocked(listConversations).mockResolvedValueOnce({
      items: [{ id: 'c', title: 'Run', kind: 'ASSISTANT', context_key: 'run:A', updated_at: '' }],
      nextCursor: null,
    });
    let finish!: () => void;
    vi.mocked(fetchConversationMessages)
      .mockImplementationOnce(() => new Promise(resolve => {
        finish = () => resolve({ items: [{ id: 'old', text: 'stale', role: 'user' }], nextCursor: null });
      }))
      .mockResolvedValueOnce({ items: [{ id: 'new', text: 'fresh', role: 'user' }], nextCursor: null });
    const page = render(<Page />);
    openChat();
    await waitFor(() => expect(fetchConversationMessages).toHaveBeenCalledTimes(1));
    page.rerender(<Page gateId="new" />);
    await ready();
    expect(vi.mocked(fetchConversationMessages).mock.calls[0]![1]?.signal?.aborted).toBe(true);
    page.rerender(<Page />);
    await ready();
    await act(async () => finish());
    expect(screen.getByText('fresh')).toBeVisible();
    expect(screen.queryByText('stale')).toBeNull();
    expect(input()).toBeEnabled();
  });

  it('does not fetch another Gate while hidden and reports denial of the Run-level list', async () => {
    const onAccessDenied = vi.fn();
    const page = render(<Page gateId="first" onAccessDenied={onAccessDenied} />);
    openChat();
    await ready();
    closeChat();
    page.rerender(<Page gateId="second" onAccessDenied={onAccessDenied} />);
    await act(async () => {});
    expect(fetchRunGates).toHaveBeenCalledTimes(1);
    expect(fetchGateChat).toHaveBeenCalledTimes(1);
    expect(fetchGateChatModels).toHaveBeenCalledTimes(1);
    vi.mocked(fetchRunGates).mockRejectedValueOnce({ status: 403 });
    openChat();
    await waitFor(() => expect(onAccessDenied).toHaveBeenCalledTimes(1));
    expect(fetchGateChat).toHaveBeenLastCalledWith('second', expect.any(AbortSignal));
  });

  it('keeps a rejected late question in its own Gate while a different Gate is answering', async () => {
    let rejectFirst!: () => void;
    let finishSecond!: () => void;
    vi.mocked(askGate)
      .mockImplementationOnce(() => new Promise((_resolve, reject) => {
        rejectFirst = () => reject(new Error('offline'));
      }))
      .mockImplementationOnce(() => new Promise(resolve => {
        finishSecond = () => resolve('second reply');
      }));
    const page = render(<Page gateId="first" />);
    openChat();
    await ready();
    write('first question');
    send();
    page.rerender(<Page gateId="second" />);
    await ready();
    write('second question');
    send();
    await act(async () => rejectFirst());
    expect(input()).toHaveValue('');
    expect(input()).toBeDisabled();
    expect(screen.queryByText('first question')).toBeNull();
    await act(async () => finishSecond());
    expect(screen.getByText('second reply')).toBeVisible();
    expect(input()).toBeEnabled();
    page.rerender(<Page gateId="first" />);
    await ready();
    expect(input()).toHaveValue('first question');
    expect(screen.queryByText('second reply')).toBeNull();
  });

  it('restores a denied Run question to the newly created thread without presenting it as sent', async () => {
    vi.mocked(streamAssistantMessage).mockRejectedValueOnce({ status: 403, message: 'forbidden' });
    render(<Page />);
    openChat();
    await ready();
    write('Run draft');
    send();
    await waitFor(() => expect(screen.getByText('forbidden')).toBeVisible());
    expect(input()).toHaveValue('Run draft');
    expect(input()).toBeDisabled();
    expect(screen.queryByTestId(ids.bubble('user'))).toBeNull();
  });

  it('keeps rejected questions verbatim and cannot post to a denied Gate', async () => {
    vi.mocked(askGate).mockRejectedValueOnce({ status: 403, message: 'forbidden' });
    const onAccessDenied = vi.fn();
    const page = render(<Page gateId="first" onAccessDenied={onAccessDenied} />);
    openChat();
    await ready();
    write('  keep\nthis  ');
    send();
    await waitFor(() => expect(input()).toHaveValue('  keep\nthis  '));
    expect(input()).toBeDisabled();
    expect(screen.getByTestId(ids.send)).toBeDisabled();
    vi.mocked(fetchGateChatModels).mockRejectedValueOnce({ status: 403 });
    vi.mocked(fetchGateChat).mockResolvedValueOnce([{ id: 'private', role: 'user', text: 'private' }]);
    page.rerender(<Page gateId="second" onAccessDenied={onAccessDenied} />);
    await act(async () => {});
    expect(onAccessDenied).not.toHaveBeenCalled();
    expect(screen.queryByText('private')).toBeNull();
    expect(input()).toHaveValue('');
    expect(input()).toBeDisabled();
    send();
    expect(askGate).toHaveBeenCalledTimes(1);
  });
});
