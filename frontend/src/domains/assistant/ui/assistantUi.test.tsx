import { describe, it, expect } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import { TESTIDS } from '@shared/index';
import type { ChatMessage } from '../model';
import { AssistantMessageList } from './AssistantMessageList';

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
  it('separates migrated messages only when the boundary is visible', () => {
    const archived = { ...message('old', 'user', 'old'), createdAt: '2026-12-29T11:00:00Z' };
    const current = { ...message('new', 'user', 'new'), createdAt: '2026-12-30T12:00:01Z' };
    const props = { newSessionAt: '2026-12-30T12:00:00Z', isTyping: false, error: null, activeThreadKey: 'chat:c1' };
    const view = render(<AssistantMessageList {...props} hasMore messages={[current]} />);
    expect(screen.queryByRole('separator')).toBeNull();
    view.rerender(<AssistantMessageList {...props} messages={[archived, current]} />);
    const separator = screen.getByRole('separator');
    expect(separator.previousElementSibling).toHaveTextContent('old');
    expect(separator.nextElementSibling).toHaveTextContent('new');
  });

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
