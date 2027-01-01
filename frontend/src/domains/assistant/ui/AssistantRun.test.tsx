import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, useSearchParams } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { RunEventSessionContext } from '@shared/auth/RunEventSessionContext';
import { TESTIDS } from '@shared/index';
import {
  askGate, bindConversation, createConversation, deleteConversation, fetchAssistantCapabilities,
  fetchAssistantChatModelCatalog, fetchAssistantChatModels, fetchConversationContext, fetchConversationMessages,
  fetchGateChat, fetchGateChatModels, fetchProposals, listConversations, previewContext, streamAssistantMessage,
} from '../api';
import { useClosedAssistantGate, useRunAssistant } from '../hooks/useRunAssistant';
import { useAssistantDraftSave } from '../hooks/useAssistantPage';
import { AssistantOverlay } from './AssistantOverlay';

vi.mock('../api', async importOriginal => ({
  ...await importOriginal<typeof import('../api')>(),
  askGate: vi.fn(),
  bindConversation: vi.fn(),
  createConversation: vi.fn(),
  deleteConversation: vi.fn(),
  fetchAssistantCapabilities: vi.fn(),
  fetchAssistantChatModelCatalog: vi.fn(),
  fetchAssistantChatModels: vi.fn(),
  fetchConversationContext: vi.fn(),
  fetchConversationMessages: vi.fn(),
  fetchGateChat: vi.fn(),
  fetchGateChatModels: vi.fn(),
  fetchProposals: vi.fn(),
  listConversations: vi.fn(),
  previewContext: vi.fn(),
  streamAssistantMessage: vi.fn(),
}));

interface State {
  gateId?: string;
  closedGate?: string;
  node?: string;
  allowed?: boolean;
  mounted?: boolean;
  session?: string;
}

function Run({ gateId, closedGate, node, allowed = true }: State) {
  const [params, navigate] = useSearchParams();
  const runId = params.get('runId')!;
  useRunAssistant(runId, allowed, gateId ?? null, node, node && 'execution-' + node);
  useClosedAssistantGate(closedGate);
  return (
    <>
      <input aria-label="Task" />
      <button onClick={() => navigate({ runId: runId === 'A' ? 'B' : 'A' })}>switch</button>
      <button onClick={() => navigate({ runId, filter: 'mine' })}>filter</button>
    </>
  );
}

function Page({ mounted = true, session = 'alice', ...state }: State) {
  return (
    <MemoryRouter initialEntries={['/run-console?runId=A']}>
      <RunEventSessionContext.Provider value={session}>
        <AssistantOverlay username={session} pageTitle="Run">{mounted && <Run {...state} />}</AssistantOverlay>
      </RunEventSessionContext.Provider>
    </MemoryRouter>
  );
}

const ids = TESTIDS.assistant;
const openChat = () => fireEvent.click(screen.getByTestId(ids.launcher));
const closeChat = () => fireEvent.click(screen.getByTestId(ids.close));
const input = () => screen.getByTestId(ids.input);
const ready = () => waitFor(() => expect(input()).toBeEnabled());
const write = (value: string) => fireEvent.change(input(), { target: { value } });
const send = () => fireEvent.click(screen.getByTestId(ids.send));
const current = {
  id: 'c', title: 'old', kind: 'ASSISTANT' as const, context_key: 'run:A', updated_at: '', created_at: '',
};

function existing() {
  vi.mocked(listConversations).mockResolvedValue({ items: [current], nextCursor: null });
  vi.mocked(fetchConversationMessages).mockResolvedValue({
    items: [{ id: 'msg', role: 'user', text: 'first question' }], nextCursor: null,
  });
}

describe('personal assistant sidebar', () => {
  afterEach(() => vi.restoreAllMocks());

  beforeEach(() => {
    sessionStorage.clear();
    localStorage.clear();
    vi.resetAllMocks();
    vi.mocked(fetchAssistantCapabilities).mockResolvedValue({ proposals_enabled: false });
    vi.mocked(fetchAssistantChatModelCatalog).mockResolvedValue({ available_models: [{ model_id: 'default' }] });
    vi.mocked(fetchAssistantChatModels).mockResolvedValue({ available_models: [] });
    vi.mocked(fetchGateChatModels).mockResolvedValue({ available_models: [] });
    vi.mocked(fetchProposals).mockResolvedValue([]);
    vi.mocked(fetchGateChat).mockResolvedValue({ id: null, messages: [], nextCursor: null, readOnly: false });
    vi.mocked(listConversations).mockResolvedValue({ items: [], nextCursor: null });
    vi.mocked(createConversation).mockResolvedValue(current);
  });

  it('waits for permission, does not mount a second panel, and removes all selectors except model', async () => {
    const view = render(<Page mounted={false} />);
    expect(screen.queryByTestId(ids.launcher)).toBeNull();
    view.rerender(<Page allowed={false} />);
    expect(screen.queryByTestId(ids.launcher)).toBeNull();
    view.rerender(<Page />);
    expect(screen.getByTestId(ids.launcher)).toBeVisible();
    expect(screen.queryByTestId(ids.window)).toBeNull();
    expect(listConversations).not.toHaveBeenCalled();
    openChat();
    await ready();
    expect(screen.getAllByTestId(ids.window)).toHaveLength(1);
    expect(screen.getByTestId(ids.pageTitle)).toHaveTextContent('Run · A');
    expect(screen.getByTestId(ids.modelSelect)).toBeVisible();
    expect(screen.queryByTestId('assistant-conversation-select')).not.toBeInTheDocument();
    expect(screen.queryByTestId('assistant-session-select')).not.toBeInTheDocument();
    expect(screen.queryByTestId('assistant-new-chat')).not.toBeInTheDocument();
    expect(createConversation).not.toHaveBeenCalled();
    view.rerender(<Page allowed={false} />);
    expect(screen.queryByTestId(ids.window)).toBeNull();
    expect(screen.queryByTestId(ids.launcher)).toBeNull();
  });

  it.each([1440, 960, 959])('resizes without replacing the main view at %i px and restores focus on close', async width => {
    vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockReturnValue(width);
    render(<Page />);
    const task = screen.getByLabelText('Task');
    fireEvent.change(task, { target: { value: 'unsaved' } });
    openChat();
    await ready();
    write('draft');
    const panel = screen.getByTestId(ids.window);
    if (width >= 960) {
      const divider = screen.getByTestId(ids.divider);
      const initial = parseInt(panel.style.width);
      expect(initial).toBe(Math.max(320, Math.round((width - 14) * .3)));
      fireEvent.keyDown(divider, { key: 'ArrowLeft' });
      expect(parseInt(panel.style.width)).toBeGreaterThan(initial);
      fireEvent.doubleClick(divider);
      expect(parseInt(panel.style.width)).toBe(initial);
    } else {
      expect(panel).toHaveClass('is-overlay');
      expect(screen.queryByTestId(ids.divider)).toBeNull();
    }
    closeChat();
    await waitFor(() => expect(screen.getByTestId(ids.launcher)).toHaveFocus());
    expect(screen.getByLabelText('Task')).toBe(task);
    expect(task).toHaveValue('unsaved');
    openChat();
    await ready();
    expect(input()).toHaveValue('draft');
    expect(deleteConversation).not.toHaveBeenCalled();
  });

  it('preserves the Run draft for filters and isolates a late B response during A → B → A', async () => {
    let finish!: (value: Awaited<ReturnType<typeof listConversations>>) => void;
    render(<Page />);
    openChat();
    await ready();
    write('draft A');
    fireEvent.click(screen.getByText('filter'));
    await ready();
    expect(input()).toHaveValue('draft A');
    vi.mocked(listConversations).mockImplementationOnce(() => new Promise(resolve => { finish = resolve; }));
    fireEvent.click(screen.getByText('switch'));
    await waitFor(() => expect(listConversations).toHaveBeenLastCalledWith(
      expect.objectContaining({ contextKey: 'run:B' })));
    expect(screen.queryByTestId(ids.input)).toBeNull();
    fireEvent.click(screen.getByText('switch'));
    await ready();
    await act(async () => finish({ items: [{ ...current, id: 'B', context_key: 'run:B' }], nextCursor: null }));
    expect(fetchConversationMessages).not.toHaveBeenCalled();
    expect(input()).toHaveValue('draft A');
  });

  it('switches only for the open Gate, refreshes the personal Gate ID and rejects an old chat reset', async () => {
    const view = render(<Page />);
    openChat();
    await ready();
    expect(fetchGateChat).not.toHaveBeenCalled();
    write('Run draft');
    view.rerender(<Page gateId="G" />);
    await ready();
    expect(fetchGateChat).toHaveBeenCalledWith('G', expect.any(AbortSignal));
    expect(input()).toHaveValue('');
    expect(screen.queryByTestId('assistant-session-select')).toBeNull();
    write('Gate question');
    vi.mocked(askGate).mockResolvedValue('Gate reply');
    vi.mocked(fetchGateChat).mockResolvedValue({
      id: 'g1', readOnly: false, messages: [{ id: 'reply', role: 'assistant', text: 'Gate reply' }], nextCursor: null,
    });
    send();
    await waitFor(() => expect(screen.getByTestId(ids.clear)).toBeEnabled());
    expect(screen.getByText('Gate reply')).toBeVisible();
    fireEvent.click(screen.getByTestId(ids.clear));
    vi.mocked(fetchGateChat).mockResolvedValue({ id: 'g2', readOnly: false, messages: [], nextCursor: null });
    fireEvent(document, new Event('visibilitychange'));
    await waitFor(() => expect(screen.getByTestId(ids.clear)).toBeDisabled());
    await waitFor(() => expect(screen.queryByTestId(ids.clearConfirm)).toBeNull());
    expect(deleteConversation).not.toHaveBeenCalled();
    view.rerender(<Page />);
    await ready();
    expect(input()).toHaveValue('Run draft');
  });

  it('keeps unsent text on cancel and resets only the expected personal chat on confirmation', async () => {
    existing();
    render(<Page />);
    openChat();
    await ready();
    write('keep');
    fireEvent.click(screen.getByTestId(ids.clear));
    fireEvent.click(screen.getByTestId(ids.clearCancel));
    expect(input()).toHaveValue('keep');
    expect(deleteConversation).not.toHaveBeenCalled();
    fireEvent.click(screen.getByTestId(ids.clear));
    vi.mocked(listConversations).mockResolvedValue({ items: [{ ...current, id: 'new' }], nextCursor: null });
    vi.mocked(fetchConversationMessages).mockResolvedValue({ items: [], nextCursor: null });
    fireEvent.click(screen.getByTestId(ids.clearConfirm));
    await waitFor(() => expect(screen.getByTestId(ids.empty)).toBeVisible());
    expect(deleteConversation).toHaveBeenCalledWith('c', null, expect.any(AbortSignal));
    expect(input()).toHaveValue('');
    expect(screen.queryByText('first question')).toBeNull();
  });

  it('previews without creating a conversation and returns to a draft in the same sidebar', async () => {
    vi.mocked(previewContext).mockResolvedValue({ prompt: 'Preview\n<script>private()</script>' });
    render(<Page />);
    openChat();
    await ready();
    write('draft');
    expect(previewContext).not.toHaveBeenCalled();
    fireEvent.click(screen.getByTestId(ids.context));
    const text = await screen.findByTestId(ids.contextPreview);
    expect(text.textContent).toBe('Preview\n<script>private()</script>');
    expect(text.querySelector('script')).toBeNull();
    expect(screen.getAllByTestId(ids.window)).toHaveLength(1);
    expect(previewContext).toHaveBeenCalledWith(expect.objectContaining({ message: 'draft' }), null, expect.any(AbortSignal), '');
    expect(createConversation).not.toHaveBeenCalled();
    expect(streamAssistantMessage).not.toHaveBeenCalled();
    fireEvent.click(screen.getByTestId(ids.contextBack));
    expect(input()).toHaveValue('draft');
  });

  it('uses the live Run node for preview and the next question without replacing the conversation', async () => {
    vi.mocked(previewContext).mockResolvedValue({ prompt: 'Selected step' });
    vi.mocked(streamAssistantMessage).mockResolvedValue(true);
    const view = render(<Page node="one" />);
    openChat();
    await ready();
    write('draft');
    fireEvent.click(screen.getByTestId(ids.context));
    await screen.findByTestId(ids.contextPreview);
    expect(vi.mocked(previewContext).mock.calls.at(-1)![0].changes).toEqual([
      { selectedNodeId: 'one', selectedNodeExecutionId: 'execution-one' },
    ]);
    fireEvent.click(screen.getByTestId(ids.contextBack));
    view.rerender(<Page node="two" />);
    expect(input()).toHaveValue('draft');
    send();
    await waitFor(() => expect(streamAssistantMessage).toHaveBeenCalledTimes(1));
    expect(vi.mocked(streamAssistantMessage).mock.calls[0]![1].changes).toEqual([
      { selectedNodeId: 'two', selectedNodeExecutionId: 'execution-two' },
    ]);
    expect(listConversations).toHaveBeenCalledTimes(1);
    expect(createConversation).toHaveBeenCalledWith('run:A', expect.any(AbortSignal));
  });

  it('loads snapshots lazily, expands the latest prompt, keeps old prompts and restores the reading position', async () => {
    existing();
    vi.mocked(fetchConversationContext).mockResolvedValue({ items: [
      { prompt: 'old', answer: 'before', status: 'DONE', created_at: '2026-12-01T10:10:00Z' },
      { prompt: 'new', answer: 'after', status: 'DONE', created_at: '2026-12-01T10:11:00Z' },
    ] });
    render(<Page />);
    openChat();
    await ready();
    const list = screen.getByTestId(ids.messages);
    Object.defineProperty(list, 'scrollHeight', { value: 1000 });
    fireEvent.scroll(list, { target: { scrollTop: 125 } });
    expect(fetchConversationContext).not.toHaveBeenCalled();
    fireEvent.click(screen.getByTestId(ids.context));
    const prompts = await screen.findAllByTestId(ids.contextPrompt);
    expect(prompts.map(item => item.textContent)).toEqual(['new', 'old']);
    expect(prompts[0]!.closest('details')).toHaveAttribute('open');
    expect(prompts[1]!.closest('details')).not.toHaveAttribute('open');
    expect(screen.getAllByTestId(ids.contextAnswer).map(row => row.textContent)).toEqual(['after', 'before']);
    expect(screen.queryByTestId(ids.contextModel)).toBeNull();
    expect(screen.queryByTestId(ids.contextFiles)).toBeNull();
    expect(screen.queryByTestId(ids.contextTools)).toBeNull();
    expect(screen.queryByTestId(ids.contextInputTokens)).toBeNull();
    expect(screen.queryByTestId(ids.contextOutputTokens)).toBeNull();
    expect(previewContext).not.toHaveBeenCalled();
    fireEvent.click(screen.getByTestId(ids.contextBack));
    expect(screen.getByTestId(ids.messages).scrollTop).toBe(125);
  });

  it('renders only the stored model, counters and reported materials and tools as plain text for each turn', async () => {
    existing();
    const files = ['docs/README.md', '<img src="/private" />'];
    const tools = ['read · done', '[shell](https://example.test)', 'read · done'];
    vi.mocked(fetchConversationContext).mockResolvedValue({ items: [
      { prompt: 'first', answer: null, status: 'FAILED', created_at: '2026-12-01T10:10:00Z',
        model: 'prior-model', details: null },
      { prompt: 'second', answer: null, status: 'SENDING', created_at: '2026-12-01T10:11:00Z',
        model: null, details: { files: [], tools: [], inputTokens: 7, outputTokens: null } },
      { prompt: 'third', answer: 'last', status: 'DONE', created_at: '2026-12-01T10:12:00Z',
        model: '<script>private()</script>', details: { files, tools, inputTokens: 123, outputTokens: 0 } },
    ] });
    render(<Page />);
    openChat();
    await ready();
    fireEvent.click(screen.getByTestId(ids.context));
    const prompts = await screen.findAllByTestId(ids.contextPrompt);
    const [last, partial, first] = prompts.map(el => within(el.closest('details')!));
    expect(last!.getByTestId(ids.contextModel).textContent).toBe('<script>private()</script>');
    expect(last!.getByTestId(ids.contextInputTokens)).toHaveTextContent('123');
    expect(last!.getByTestId(ids.contextOutputTokens)).toHaveTextContent('0');
    expect(within(last!.getByTestId(ids.contextFiles)).getAllByRole('listitem').map(row => row.textContent)).toEqual(files);
    expect(within(last!.getByTestId(ids.contextTools)).getAllByRole('listitem').map(row => row.textContent)).toEqual(tools);
    expect(screen.getByTestId(ids.contextPanel).querySelector('script,img,a')).toBeNull();
    expect(partial!.getByTestId(ids.contextInputTokens)).toHaveTextContent('7');
    expect(partial!.queryByTestId(ids.contextOutputTokens)).toBeNull();
    expect(partial!.queryByTestId(ids.contextModel)).toBeNull();
    expect(partial!.queryByTestId(ids.contextTools)).toBeNull();
    expect(partial!.queryByTestId(ids.contextFiles)).toBeNull();
    expect(first!.getByTestId(ids.contextModel)).toHaveTextContent('prior-model');
    expect(first!.queryByTestId(ids.contextInputTokens)).toBeNull();
  });

  it('drops Gate snapshots after access is revoked and never requests a preview as a fallback', async () => {
    vi.mocked(fetchGateChat).mockResolvedValue({ id: 'personal', readOnly: true, messages: [], nextCursor: null });
    vi.mocked(fetchConversationContext).mockResolvedValueOnce({ items: [
      { prompt: 'gate question', answer: 'gate answer', status: 'DONE', created_at: '2026-12-01T10:11:00Z',
        details: { files: ['private.md'], tools: [], inputTokens: null, outputTokens: null } },
    ] }).mockRejectedValue({ status: 403 });
    render(<Page gateId="G" />);
    openChat();
    await screen.findByTestId(ids.readOnly);
    expect(screen.getByTestId(ids.clear)).toBeDisabled();
    fireEvent.click(screen.getByTestId(ids.context));
    expect(await screen.findByTestId(ids.contextFiles)).toHaveTextContent('private.md');
    expect(fetchConversationContext).toHaveBeenCalledWith('personal', expect.any(AbortSignal));
    fireEvent.click(screen.getByTestId(ids.contextBack));
    fireEvent.click(screen.getByTestId(ids.context));
    await screen.findByRole('alert');
    expect(screen.queryByTestId(ids.contextPrompt)).toBeNull();
    expect(screen.queryByTestId(ids.contextFiles)).toBeNull();
    expect(previewContext).not.toHaveBeenCalled();
  });

  it('switches an open Gate to read-only when another reviewer closes it and keeps the Run editable', async () => {
    vi.mocked(fetchGateChat).mockResolvedValue({
      id: 'personal', readOnly: false, messages: [{ id: 'a', role: 'assistant', text: 'Gate answer' }], nextCursor: null,
    });
    vi.mocked(fetchConversationContext).mockResolvedValue({ items: [] });
    const view = render(<Page gateId="G" />);
    openChat();
    await ready();
    write('unsent');
    fireEvent.click(screen.getByTestId(ids.clear));
    await screen.findByTestId(ids.clearConfirm);
    view.rerender(<Page gateId="G" closedGate="G" />);
    await waitFor(() => expect(screen.queryByTestId(ids.clearConfirm)).toBeNull());
    expect(screen.getByTestId(ids.readOnly)).toBeVisible();
    expect(screen.getByText('Gate answer')).toBeVisible();
    expect(input()).toBeDisabled();
    expect(screen.getByTestId(ids.clear)).toBeDisabled();
    expect(screen.getByTestId(ids.send)).toBeDisabled();
    fireEvent.click(screen.getByTestId(ids.context));
    await waitFor(() => expect(fetchConversationContext).toHaveBeenCalledTimes(1));
    expect(previewContext).not.toHaveBeenCalled();
    expect(deleteConversation).not.toHaveBeenCalled();
    expect(askGate).not.toHaveBeenCalled();
    view.rerender(<Page closedGate="G" />);
    await ready();
    expect(input()).toHaveValue('');
    expect(screen.queryByTestId(ids.readOnly)).toBeNull();
  });

  it('does not cancel a reply on close and aborts it on loss of rights', async () => {
    existing();
    let signal!: AbortSignal;
    vi.mocked(streamAssistantMessage).mockImplementation(async (_id, _ctx, abort, emit) => {
      signal = abort;
      emit({ type: 'message', text: 'partial' });
      return new Promise(() => {});
    });
    const view = render(<Page />);
    openChat();
    await ready();
    write('question');
    send();
    await screen.findByText('partial');
    expect(screen.getByTestId(ids.clear)).toBeDisabled();
    closeChat();
    expect(signal.aborted).toBe(false);
    openChat();
    await screen.findByText('partial');
    view.rerender(<Page allowed={false} />);
    expect(signal.aborted).toBe(true);
    expect(screen.queryByText('partial')).toBeNull();
  });

  it('does not expose a draft to the next user in the same browser', async () => {
    const view = render(<Page />);
    openChat();
    await ready();
    write('alice only');
    view.rerender(<Page session="bob" />);
    openChat();
    await ready();
    expect(input()).toHaveValue('');
    expect(JSON.stringify(sessionStorage)).not.toContain('alice only');
  });

  it('moves a draft to the saved object only on an explicit successful save', async () => {
    function Save() {
      const bind = useAssistantDraftSave();
      return <button onClick={() => void bind('catalog-id')}>save</button>;
    }
    render(<MemoryRouter initialEntries={['/skills/create']}><AssistantOverlay username="alice"><Save /></AssistantOverlay></MemoryRouter>);
    openChat();
    await ready();
    expect(vi.mocked(listConversations).mock.calls[0]![0].contextKey).toMatch(/^draft:SKILL_EDITOR:/);
    vi.mocked(streamAssistantMessage).mockResolvedValue(true);
    write('draft question');
    send();
    await ready();
    write('unsent follow-up');
    vi.mocked(listConversations).mockResolvedValue({
      items: [{ ...current, context_key: 'skill-editor:catalog-id' }], nextCursor: null,
    });
    vi.mocked(fetchConversationMessages).mockResolvedValue({ items: [], nextCursor: null });
    expect(bindConversation).not.toHaveBeenCalled();
    fireEvent.click(screen.getByText('save'));
    await waitFor(() => expect(bindConversation).toHaveBeenCalledWith('c', 'skill-editor:catalog-id'));
    await waitFor(() => expect(listConversations).toHaveBeenLastCalledWith(
      expect.objectContaining({ contextKey: 'skill-editor:catalog-id' })));
    await ready();
    expect(input()).toHaveValue('unsent follow-up');
  });
});
