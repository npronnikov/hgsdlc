import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  getFirstRunStatus, getRuntimeSettings, getScmProviderConfigs, repairCatalog, updateCatalogSettings,
} from '../api/settingsApi';
import { FirstRunSetupEntry } from './FirstRunSetupEntry';
import { FirstRunSetupPage } from './FirstRunSetupPage';

const session = vi.hoisted(() => ({ admin: true }));
vi.mock('@shared/index', async (importOriginal) => ({
  ...await importOriginal<typeof import('@shared/index')>(),
  useAuth: () => ({ user: { permissions: { users_manage: session.admin } } }),
}));
vi.mock('../api/settingsApi', () => ({
  getFirstRunStatus: vi.fn(),
  getRuntimeSettings: vi.fn(),
  getScmProviderConfigs: vi.fn(),
  repairCatalog: vi.fn(),
  updateCatalogSettings: vi.fn(),
}));

const emptyCatalog = {
  scm_configured: true, agent_configured: true, catalog_empty: true, compatible_flow: false,
};

function renderEntry(setupPage = <div>Setup route</div>) {
  return render(
    <MemoryRouter initialEntries={['/overview']}>
      <Routes>
        <Route path="/overview" element={<FirstRunSetupEntry>Overview content</FirstRunSetupEntry>} />
        <Route path="/first-run-setup" element={setupPage} />
        <Route path="/projects" element={<div>Projects content</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

function mockCatalogSetup() {
  vi.mocked(getFirstRunStatus).mockResolvedValue(emptyCatalog);
  vi.mocked(getRuntimeSettings).mockResolvedValue({
    catalog_repo_url: 'https://git.example.com/team/catalog.git',
    catalog_default_branch: 'main',
    catalog_scm_provider_id: 'scm-1',
  });
  vi.mocked(getScmProviderConfigs).mockResolvedValue([
    { id: 'scm-1', enabled: true, name: 'Git', scm_provider: 'github' },
  ]);
  vi.mocked(updateCatalogSettings).mockResolvedValue(undefined);
}

describe('first run startup', () => {
  beforeEach(() => {
    session.admin = true;
    vi.resetAllMocks();
  });

  it('opens setup when only the catalog is empty', async () => {
    vi.mocked(getFirstRunStatus).mockResolvedValue(emptyCatalog);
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

  it.each([
    { compatibleFlow: true, action: 'Go to projects', destination: 'Projects content' },
    { compatibleFlow: false, action: 'Go to home', destination: 'Overview content' },
  ])('finishes setup and follows $action', async ({ compatibleFlow, action, destination }) => {
    mockCatalogSetup();
    vi.mocked(repairCatalog).mockImplementation(async () => {
      vi.mocked(getFirstRunStatus).mockResolvedValue({
        ...emptyCatalog, catalog_empty: false, compatible_flow: compatibleFlow,
      });
      return { status: 'completed', scanned_skills: 2 };
    });
    const user = userEvent.setup();
    const { container } = renderEntry(<FirstRunSetupPage />);

    await user.click(await screen.findByRole('button', { name: 'Save and import' }));
    expect(await screen.findByText('Catalog imported')).toBeInTheDocument();
    expect(container.querySelector('.ant-alert')).toBeNull();
    expect(screen.queryByText('Continue later')).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Finish setup' }));

    expect(screen.getByRole('heading', { name: 'Setup complete' })).toHaveFocus();
    expect(screen.getByText('You can now create your first project.')).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: 'Import the catalog' })).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Go to projects' })).toHaveAttribute('href', '/projects');
    expect(screen.getByRole('link', { name: 'Go to home' })).toHaveAttribute('href', '/overview');
    await user.click(screen.getByRole('link', { name: action }));
    expect(await screen.findByText(destination)).toBeInTheDocument();
  });

  it('displays an import failure in the form and keeps the import action available', async () => {
    mockCatalogSetup();
    vi.mocked(repairCatalog).mockRejectedValue(new Error('Repository unavailable'));
    const user = userEvent.setup();
    renderEntry(<FirstRunSetupPage />);

    await user.click(await screen.findByRole('button', { name: 'Save and import' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Repository unavailable');
    expect(screen.getByRole('button', { name: 'Save and import' })).toBeEnabled();
    expect(screen.queryByRole('button', { name: 'Finish setup' })).not.toBeInTheDocument();
  });
});
