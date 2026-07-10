import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import AppShell from './AppShell.jsx';
import { apiRequest } from '../api/request.js';

vi.mock('../auth/AuthContext.jsx', () => ({
  useAuth: () => ({
    user: { username: 'alice', roles: ['ADMIN'] },
    logout: vi.fn(),
  }),
}));

vi.mock('../theme/ThemeContext.jsx', () => ({
  useThemeMode: () => ({
    isDark: false,
    toggleMode: vi.fn(),
  }),
}));

vi.mock('../api/request.js', () => ({
  apiRequest: vi.fn(),
}));

function renderShell() {
  return render(
    <MemoryRouter initialEntries={['/overview']}>
      <Routes>
        <Route path="/" element={<AppShell />}>
          <Route path="overview" element={<div>Overview content</div>} />
        </Route>
      </Routes>
    </MemoryRouter>,
  );
}

describe('AppShell version dialog', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    apiRequest.mockResolvedValue({
      version: '1.0.0',
      nightly: false,
      release_notes: '## Version 1.0\n\n- Added Role model',
      commit_sha: 'abcdef1234567890',
      commit_sha_short: 'abcdef1',
    });
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText: vi.fn().mockResolvedValue(undefined) },
    });
  });

  it('opens version details from the user menu and copies the build commit', async () => {
    renderShell();

    fireEvent.click(screen.getByText('AL').closest('.profile-menu-trigger'));
    expect(await screen.findByText('Version', {}, { timeout: 1000 })).toBeInTheDocument();
    expect(document.querySelector('.ant-dropdown-menu-item-divider')).toBeInTheDocument();
    fireEvent.click(await screen.findByText('Version', {}, { timeout: 1000 }));

    expect(await screen.findByRole('dialog')).toBeInTheDocument();
    expect(screen.getByText('HG SDLC Version')).toBeInTheDocument();
    expect(apiRequest).toHaveBeenCalledWith('/system/version');
    expect(screen.getByText('1.0.0')).toBeInTheDocument();
    expect(screen.getByText('No')).toBeInTheDocument();
    expect(screen.getByText('abcdef1')).toBeInTheDocument();
    expect(screen.getByText('Added Role model')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: /copy commit hash/i }));

    await waitFor(() => {
      expect(navigator.clipboard.writeText).toHaveBeenCalledWith('abcdef1234567890');
    });
  });
});
