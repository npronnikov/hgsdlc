import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { Modal } from 'antd';
import Settings from './Settings.jsx';
import { apiRequest } from '../api/request.js';

vi.mock('../api/request.js', () => ({ apiRequest: vi.fn() }));
vi.mock('../auth/AuthContext.jsx', () => ({
  useAuth: () => ({ user: { roles: ['ADMIN'] } }),
}));
vi.mock('../theme/ThemeContext.jsx', () => ({
  useThemeMode: () => ({ isDark: false }),
}));
vi.mock('../components/HeaderActionsPortal.jsx', () => ({
  default: ({ children }) => <>{children}</>,
}));
vi.mock('@monaco-editor/react', () => ({
  default: ({ value = '', onChange }) => (
    <textarea
      aria-label="monaco-editor"
      value={value}
      onChange={(event) => onChange?.(event.target.value)}
    />
  ),
}));
vi.mock('../utils/monacoTheme.js', async () => {
  const actual = await vi.importActual('../utils/monacoTheme.js');
  return {
    ...actual,
    configureMonacoThemes: vi.fn(),
    getMonacoThemeName: vi.fn(() => 'vs'),
  };
});

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/settings']}>
      <Settings />
    </MemoryRouter>,
  );
}

describe('Settings catalog repair', () => {
  const originalGetComputedStyle = window.getComputedStyle;
  let warningSpy;

  beforeEach(() => {
    apiRequest.mockReset();
    window.getComputedStyle = (element) => originalGetComputedStyle(element);
    warningSpy = vi.spyOn(Modal, 'warning').mockImplementation(() => ({
      destroy: vi.fn(),
      update: vi.fn(),
    }));
    apiRequest.mockImplementation(async (path) => {
      if (path === '/settings/runtime') {
        return {
          workspace_root: '/tmp/workspace',
          coding_agent: 'qwen',
          ai_timeout_seconds: 900,
          allow_parallel_runs: true,
          prompt_language: 'en',
          catalog_repo_url: 'https://github.com/org/catalog.git',
          catalog_default_branch: 'main',
          catalog_verify_checksum: true,
          git_username: 'git-bot',
          scm_provider: 'github',
          scm_api_base_url: 'https://api.github.com',
          local_git_username: 'hgsdlc',
          local_git_email: 'hgsdlc@example.com',
        };
      }
      if (path === '/settings/catalog/repair') {
        return {
          status: 'completed_with_errors',
          mode: 'pull_remote',
          scanned_rules: 1,
          scanned_skills: 2,
          scanned_subagents: 3,
          scanned_flows: 4,
          inserted: 5,
          updated: 6,
          skipped: 7,
          errors: [{ path: 'subagents/reviewer/1.0/metadata.yaml', message: 'example' }],
        };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
  });

  afterEach(() => {
    vi.restoreAllMocks();
    window.getComputedStyle = originalGetComputedStyle;
    document.body.innerHTML = '';
  });

  it('shows scanned subagents in repair summary', async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(await screen.findByText('Catalog Settings'));
    await user.click(screen.getByRole('button', { name: 'Repair Catalog' }));
    await user.click(await screen.findByRole('button', { name: 'Pull Remote' }));

    expect(warningSpy).toHaveBeenCalled();
    const { container } = render(warningSpy.mock.calls[0][0].content);
    expect(container).toHaveTextContent('subagents=3');
  });
});
