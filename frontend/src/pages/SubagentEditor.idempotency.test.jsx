import { describe, it, expect, vi, beforeEach } from 'vitest';
import { act, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { Modal } from 'antd';
import SubagentEditor from './SubagentEditor.jsx';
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
      aria-label="subagent-definition"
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

function renderCreatePage() {
  return render(
    <MemoryRouter initialEntries={['/subagents/create']}>
      <Routes>
        <Route path="/subagents/create" element={<SubagentEditor />} />
      </Routes>
    </MemoryRouter>,
  );
}

function renderExistingPage() {
  return render(
    <MemoryRouter initialEntries={['/subagents/reviewer']}>
      <Routes>
        <Route path="/subagents/:subagentId" element={<SubagentEditor />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('SubagentEditor idempotency', () => {
  beforeEach(() => {
    apiRequest.mockReset();
    apiRequest.mockImplementation(async (path) => {
      if (path === '/subagents/tags') {
        return [];
      }
      if (path === '/subagents/reviewer/save') {
        return {
          subagent_id: 'reviewer',
          name: 'Reviewer',
          description: 'Reviews code changes',
          coding_agent: 'qwen',
          team_code: 'TEAM',
          platform_code: 'FRONT',
          tags: [],
          scope: 'team',
          lifecycle_status: 'active',
          status: 'draft',
          publication_status: 'draft',
          version: '0.1',
          resource_version: 1,
          definition_content: '# Reviewer',
        };
      }
      if (path === '/subagents/reviewer/versions') {
        return [];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
  });

  it('sends Idempotency-Key when saving a draft', async () => {
    const user = userEvent.setup();
    renderCreatePage();

    await user.type(screen.getByPlaceholderText('Reviewer'), 'Reviewer');
    await user.type(screen.getByPlaceholderText('reviewer'), 'reviewer');
    await user.type(screen.getByPlaceholderText('Brief description of the Subagent purpose'), 'Reviews code changes');
    await user.type(screen.getByPlaceholderText('platform-team'), 'TEAM');
    await user.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => {
      expect(apiRequest).toHaveBeenCalledWith(
        '/subagents/reviewer/save',
        expect.objectContaining({
          method: 'POST',
          headers: expect.objectContaining({
            'Idempotency-Key': expect.any(String),
          }),
        }),
      );
    });
  });
});

describe('SubagentEditor publication actions', () => {
  beforeEach(() => {
    apiRequest.mockReset();
    apiRequest.mockImplementation(async (path) => {
      if (path === '/subagents/tags') {
        return [];
      }
      if (path === '/subagents/reviewer') {
        return {
          subagent_id: 'reviewer',
          name: 'Reviewer',
          description: 'Reviews code changes',
          coding_agent: 'qwen',
          team_code: 'TEAM',
          platform_code: 'FRONT',
          tags: [],
          scope: 'organization',
          lifecycle_status: 'active',
          status: 'published',
          publication_status: 'published',
          version: '1.0',
          resource_version: 5,
          definition_content: '# Reviewer',
        };
      }
      if (path === '/subagents/reviewer/versions') {
        return [
          {
            version: '1.0',
            status: 'published',
            publication_status: 'published',
            resource_version: 5,
            scope: 'organization',
          },
        ];
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
  });

  it('creates a new draft version from a published subagent', async () => {
    const user = userEvent.setup();
    renderExistingPage();

    await user.click(await screen.findByRole('button', { name: 'Create new version 1.1' }));

    await waitFor(() => {
      expect(screen.getByRole('button', { name: 'Save' })).toBeInTheDocument();
    });
    expect(screen.queryByRole('button', { name: 'Request publication' })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Publish' })).not.toBeInTheDocument();
  });

  it('shows and deletes an existing draft version', async () => {
    const user = userEvent.setup();
    const confirmSpy = vi.spyOn(Modal, 'confirm').mockImplementation(() => ({
      destroy: vi.fn(),
      update: vi.fn(),
    }));
    apiRequest.mockImplementation(async (path, options) => {
      if (path === '/subagents/tags') {
        return [];
      }
      if (path === '/subagents/reviewer') {
        return {
          subagent_id: 'reviewer',
          name: 'Reviewer',
          description: 'Reviews code changes',
          coding_agent: 'qwen',
          team_code: 'TEAM',
          platform_code: 'FRONT',
          tags: [],
          scope: 'organization',
          lifecycle_status: 'active',
          status: 'draft',
          publication_status: 'draft',
          version: '1.1',
          resource_version: 7,
          definition_content: '# Reviewer',
        };
      }
      if (path === '/subagents/reviewer/versions') {
        return [
          {
            version: '1.0',
            status: 'published',
            publication_status: 'published',
            resource_version: 5,
            scope: 'organization',
          },
          {
            version: '1.1',
            status: 'draft',
            publication_status: 'draft',
            resource_version: 7,
            scope: 'organization',
          },
        ];
      }
      if (path === '/subagents/reviewer/versions/1.1/draft' && options?.method === 'DELETE') {
        return {};
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderExistingPage();

    await user.click(await screen.findByRole('button', { name: 'Delete draft' }));

    expect(confirmSpy).toHaveBeenCalledWith(expect.objectContaining({
      title: 'Delete draft subagent?',
      okText: 'Delete',
    }));
    await act(async () => {
      await confirmSpy.mock.calls[0][0].onOk();
    });

    await waitFor(() => {
      expect(apiRequest).toHaveBeenCalledWith('/subagents/reviewer/versions/1.1/draft', { method: 'DELETE' });
    });

    confirmSpy.mockRestore();
  });
});
