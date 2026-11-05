import { cleanup, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import i18n, { initI18n } from '../../../../shared/i18n';
import { ApiKeysSection } from './ApiKeysSection';

initI18n();

vi.mock('../hooks', async () => {
  const actual = await vi.importActual<typeof import('../hooks')>('../hooks');
  return {
    ...actual,
    useApiKeys: () => ({
      keys: [],
      keysLoading: false,
      projectsById: {},
      revoking: null,
      saveFeedback: {
        begin: () => 0,
        fail: () => true,
        record: () => undefined,
        clear: () => undefined,
        onFieldEdit: () => undefined,
        hasErrors: false,
        summaryError: null,
        fieldErrors: {},
      },
      load: vi.fn(),
      revoke: vi.fn(),
    }),
    listActiveProjects: vi.fn().mockResolvedValue([]),
  };
});

describe('ApiKeysSection', () => {
  beforeEach(() => {
    const headerRoot = document.createElement('div');
    headerRoot.id = 'hg-header-actions-root';
    document.body.appendChild(headerRoot);
  });

  afterEach(async () => {
    cleanup();
    document.getElementById('hg-header-actions-root')?.remove();
    await i18n.changeLanguage('en');
  });

  it('opens key creation from the API keys list', async () => {
    const user = userEvent.setup();
    render(<ApiKeysSection readOnly={false} />);

    const createButton = screen.getByRole('button', { name: 'New API key' });
    expect(createButton.parentElement).toContainElement(screen.getByRole('heading', { name: 'API keys' }));
    expect(document.getElementById('hg-header-actions-root')).not.toContainElement(createButton);
    await user.click(createButton);

    expect(within(await screen.findByRole('dialog')).getByText('Generate API Key')).toBeInTheDocument();
  });

  it('disables creation when settings are read only', async () => {
    render(<ApiKeysSection readOnly />);
    expect(screen.getByRole('button', { name: 'New API key' })).toBeDisabled();
  });
});
