import { beforeEach, describe, expect, it, vi } from 'vitest';
import i18n from 'i18next';
import { fireEvent, render, screen } from '@testing-library/react';
import { CallbackTokenRevealModal } from './CallbackTokenRevealModal';

beforeEach(async () => { await i18n.changeLanguage('en'); });

describe('CallbackTokenRevealModal', () => {
  it('reveals a one-time token and clears it when closed', () => {
    const close = vi.fn();
    const { rerender } = render(<CallbackTokenRevealModal token="hgdcb_once" onClose={close} />);
    expect(screen.getByText(/shown once/i)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /copy token/i })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /I saved the token/i }));
    expect(close).toHaveBeenCalledOnce();
    rerender(<CallbackTokenRevealModal token={null} onClose={close} />);
    expect(screen.queryByText(/shown once/i)).not.toBeInTheDocument();
  });
});
