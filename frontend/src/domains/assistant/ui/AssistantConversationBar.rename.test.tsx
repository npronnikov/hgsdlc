/**
 * Фикстуры readable-validation-errors 9.6: модалка rename чата показывает
 * server reason через shared feedback (ErrorSummary + ошибка поля), держит
 * отвергнутый черновик и снимает диагностику при правке заголовка.
 */

import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { ApiRequestError, TESTIDS, useServerFeedback, type ServerFeedback } from '@shared/index';
import { AssistantConversationBar } from './AssistantConversationBar';
import type { ConversationSummary } from '../model';

const CONV: ConversationSummary = {
  id: 'c1',
  title: 'Old title',
  kind: 'ASSISTANT',
  context_key: null,
  updated_at: '2026-08-20T00:00:00Z',
};

function Harness({
  failWith,
  onRenameExtra,
}: {
  failWith?: unknown;
  onRenameExtra?: (fb: ServerFeedback) => Promise<boolean>;
}): JSX.Element {
  const renameFeedback = useServerFeedback();
  const onRename = async (): Promise<boolean> => {
    if (onRenameExtra) return onRenameExtra(renameFeedback);
    renameFeedback.record(failWith);
    return false;
  };
  return (
    <AssistantConversationBar
      conversations={[CONV]}
      activeId="c1"
      loading={false}
      disabled={false}
      onSelect={vi.fn()}
      onNew={vi.fn()}
      onRename={onRename}
      renameFeedback={renameFeedback}
      scope="context"
      onScopeChange={vi.fn()}
    />
  );
}

function openRenameModal(): void {
  fireEvent.click(screen.getByTestId(TESTIDS.assistant.rename));
}

function input(): HTMLInputElement {
  return screen.getByTestId<HTMLInputElement>(TESTIDS.assistant.renameInput);
}

describe('AssistantConversationBar rename feedback', () => {
  it('title max_length violation: field error + summary, draft kept', async () => {
    render(<Harness failWith={new ApiRequestError(
      'validation_error: Check the submitted values',
      'validation_error',
      [],
      400,
      [{ code: 'max_length', location: 'body', path: '/title', message: 'size must be <= 200', params: { max: 200, unit: 'characters' } }],
    )} />);
    openRenameModal();

    fireEvent.change(input(), { target: { value: 'x'.repeat(201) } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    // модалка осталась открытой, черновик цел
    const modal = await screen.findByRole('dialog');
    expect(within(modal).getByTestId(TESTIDS.assistant.renameInput)).toHaveValue('x'.repeat(201));
    // причина сервера — размеченная строка поля + строка сводки, а не generic-фолбэк
    await waitFor(() => expect(within(modal).getByRole('alert')).toBeInTheDocument());
    expect(
      within(within(modal).getByRole('alert')).getByText('Title: maximum 200 characters'),
    ).toBeInTheDocument();
    expect(input().className).toContain('ant-input-status-error');
  });

  it('editing the title dismisses the stale field diagnostic', async () => {
    render(<Harness failWith={new ApiRequestError(
      'validation_error: Check the submitted values',
      'validation_error',
      [],
      400,
      [{ code: 'invalid_format', location: 'body', path: '/title', message: 'must not contain control chars' }],
    )} />);
    openRenameModal();
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    const modal = await screen.findByRole('dialog');
    await waitFor(() => expect(within(modal).getByRole('alert')).toBeInTheDocument());

    fireEvent.change(input(), { target: { value: 'Clean title' } });
    await waitFor(() => expect(within(modal).queryByRole('alert')).not.toBeInTheDocument());
    expect(input()).toHaveValue('Clean title');
  });

  it('unknown legacy message is shown verbatim in the summary', async () => {
    render(<Harness failWith={new ApiRequestError(
      'conflict: Conversation is archived',
      'conflict',
      ['Conversation is archived'],
      409,
    )} />);
    openRenameModal();
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    const modal = await screen.findByRole('dialog');
    await waitFor(() => expect(within(modal).getByRole('alert')).toBeInTheDocument());
    expect(within(modal).getByText('Conversation is archived')).toBeInTheDocument();
  });

  it('success closes the modal and clears feedback for the next open', async () => {
    let rejectOnce = true;
    render(
      <Harness
        onRenameExtra={async (fb) => {
          if (rejectOnce) {
            rejectOnce = false;
            fb.record(new ApiRequestError('conflict: Archived', 'conflict', ['Archived'], 409));
            return false;
          }
          fb.clear();
          return true;
        }}
      />,
    );
    openRenameModal();
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    const modal = await screen.findByRole('dialog');
    await waitFor(() => expect(within(modal).getByRole('alert')).toBeInTheDocument());

    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

    // повторное открытие — без остаточных диагностик
    openRenameModal();
    const reopened = await screen.findByRole('dialog');
    expect(within(reopened).queryByRole('alert')).not.toBeInTheDocument();
  });
});
