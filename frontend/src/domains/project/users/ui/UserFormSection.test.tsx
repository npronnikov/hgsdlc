import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import { UserFormSection } from './UserFormSection';

const teamOptions = [{ value: 'team-1', label: 'Core team' }];

describe('UserFormSection', () => {
  it('clears previously entered create-user fields when opening a new create dialog', async () => {
    const user = userEvent.setup();
    const props = {
      editingUser: null,
      submitting: false,
      teamOptions,
      defaultAccountType: 'team' as const,
      defaultTeamId: 'team-1',
      isSelf: () => false,
      onSubmit: vi.fn(),
      onClose: vi.fn(),
    };

    const { rerender } = render(<UserFormSection {...props} open />);

    await user.type(screen.getByLabelText('Username'), 'alice');
    await user.type(screen.getByLabelText('Display name'), 'Alice');
    await user.type(screen.getByLabelText('Password'), 'secret1');

    rerender(<UserFormSection {...props} open={false} />);
    await waitFor(() => {
      expect(screen.queryByLabelText('Username')).not.toBeInTheDocument();
    });

    rerender(<UserFormSection {...props} open />);

    expect(screen.getByLabelText('Username')).toHaveValue('');
    expect(screen.getByLabelText('Display name')).toHaveValue('');
    expect(screen.getByLabelText('Password')).toHaveValue('');
  });
});
