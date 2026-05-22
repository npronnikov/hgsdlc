import { fireEvent, render, screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { TESTIDS } from '@shared/index';
import { AssistantConversationBar } from './AssistantConversationBar';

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
