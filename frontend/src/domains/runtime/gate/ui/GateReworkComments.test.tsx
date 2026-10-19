import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { useReworkComments } from '../hooks/useReworkComments';
import { commentFixture, generalCommentFixture, selectionContext } from '../testing/commentFixtures';
import { GateReworkComments } from './GateReworkComments';
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string, values?: { body?: string }) => `${key}${values?.body ? ': ' + values.body : ''}` }) }));
const root = commentFixture({ id: 'root', body: 'root context', replies: ['one', 'two'].map((id) => ({
  id, gate_id: 'gate-1', root_comment_id: 'root', author_user_id: 'u', author_username: 'QA', author_role: 'QA',
  body: `reply ${id}`, created_at: 'now', client_request_id: id,
})) });
function Picker({ onJump }: { onJump: ReturnType<typeof vi.fn> }) {
  const selection = useReworkComments({ gateId: 'gate-1', actorId: 'owner', comments: [root,
    commentFixture({ id: 'other', body: 'singleton' }), generalCommentFixture()] });
  return <GateReworkComments selection={selection} onJump={onJump} />;
}
describe('GateReworkComments', () => {
  it('groups code comments by linked file and expands replies with independent branch checkboxes', () => {
    const onJump = vi.fn(); const { container } = render(<Picker onJump={onJump} />);
    expect(screen.queryByText('general topic')).toBeNull();
    expect(screen.getByText('root context')).toBeVisible();
    expect(screen.queryByText('reply one')).toBeNull();
    expect(container.querySelectorAll('.gate-rework-comment-group')).toHaveLength(1);
    fireEvent.click(screen.getByRole('link', { name: 'backend/src/a.ts' }));
    expect(onJump).toHaveBeenCalledWith(selectionContext);
    fireEvent.click(screen.getByRole('button', { name: 'gate.review.reworkComments.expand' }));
    fireEvent.click(screen.getByRole('checkbox', { name: /include: reply one/ }));
    expect(screen.getByRole('checkbox', { name: /include: root context/ })).toBePartiallyChecked();
    fireEvent.click(screen.getByRole('checkbox', { name: /include: reply two/ }));
    expect(screen.getByRole('checkbox', { name: /include: root context/ })).not.toBeChecked();
    fireEvent.click(screen.getByRole('checkbox', { name: /include: root context/ }));
    expect(screen.getByRole('checkbox', { name: /include: reply one/ })).toBeChecked();
    expect(screen.getByRole('checkbox', { name: /include: reply two/ })).toBeChecked();
    fireEvent.click(screen.getByRole('button', { name: 'gate.review.reworkComments.collapseAll' }));
    expect(screen.queryByText('reply one')).toBeNull();
  });
});
