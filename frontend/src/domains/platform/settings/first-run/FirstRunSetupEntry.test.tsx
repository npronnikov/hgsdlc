import { render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { getFirstRunStatus } from '../api/settingsApi';
import { FirstRunSetupEntry, FirstRunSetupProvider } from './FirstRunSetupEntry';

const session = vi.hoisted(() => ({ admin: true }));
vi.mock('@shared/index', async (importOriginal) => ({
  ...await importOriginal<typeof import('@shared/index')>(),
  useAuth: () => ({ user: { permissions: { users_manage: session.admin } } }),
}));
vi.mock('../api/settingsApi', () => ({ getFirstRunStatus: vi.fn() }));

function renderEntry() {
  return render(
    <MemoryRouter initialEntries={['/overview']}>
      <FirstRunSetupProvider>
        <Routes>
          <Route path="/overview" element={<FirstRunSetupEntry>Overview content</FirstRunSetupEntry>} />
          <Route path="/first-run-setup" element={<div>Setup route</div>} />
        </Routes>
      </FirstRunSetupProvider>
    </MemoryRouter>,
  );
}

describe('first run startup', () => {
  beforeEach(() => {
    session.admin = true;
    vi.resetAllMocks();
  });

  it('opens setup when only the catalog is empty', async () => {
    vi.mocked(getFirstRunStatus).mockResolvedValue({
      scm_configured: true, agent_configured: true, catalog_empty: true, compatible_flow: false,
    });
    renderEntry();
    expect(await screen.findByText('Setup route')).toBeInTheDocument();
  });

  it('leaves overview available with any existing catalog content once SCM and Runtime are configured', async () => {
    vi.mocked(getFirstRunStatus).mockResolvedValue({
      scm_configured: true, agent_configured: true, catalog_empty: false, compatible_flow: false,
    });
    renderEntry();
    expect(await screen.findByText('Overview content')).toBeInTheDocument();
    expect(screen.queryByText('Setup route')).not.toBeInTheDocument();
  });

  it('does not request setup status for a non-admin', () => {
    session.admin = false;
    renderEntry();
    expect(screen.getByText('Overview content')).toBeInTheDocument();
    expect(getFirstRunStatus).not.toHaveBeenCalled();
  });
});
