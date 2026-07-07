import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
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
    await user.click(screen.getByRole('button', { name: 'Save draft' }));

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
