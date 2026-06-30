import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import SkillEditor from './SkillEditor.jsx';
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
    <MemoryRouter initialEntries={['/skills/my-skill']}>
      <Routes>
        <Route path="/skills/:skillId" element={<SkillEditor />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('SkillEditor publication actions', () => {
  beforeEach(() => {
    apiRequest.mockReset();
    apiRequest.mockImplementation(async (path) => {
      if (path === '/skills/my-skill') {
        return {
          skill_id: 'my-skill',
          name: 'My Skill',
          description: 'Skill description',
          coding_agent: 'qwen',
          team_code: 'TEAM',
          platform_code: 'FRONT',
          tags: [],
          skill_kind: 'analysis',
          scope: 'organization',
          lifecycle_status: 'active',
          publication_status: 'published',
          status: 'published',
          version: '1.0',
          resource_version: 5,
          forked_from: '',
          skill_markdown: '# Skill',
        };
      }
      if (path === '/skills/my-skill/versions') {
        return [
          {
            skill_id: 'my-skill',
            version: '1.0',
            status: 'published',
            scope: 'organization',
            canonical_name: 'my-skill@1.0',
            resource_version: 5,
          },
        ];
      }
      if (path === '/skills/tags') {
        return [];
      }
      if (path === '/skill-templates/qwen') {
        return { frontmatterSummary: [], template: '' };
      }
      if (path === '/skills/my-skill/versions/1.0/files') {
        throw new Error('fallback to skill_markdown');
      }
      throw new Error(`Unexpected API path: ${path}`);
    });
  });

  it('hides Request publication while editing a new draft version', async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(await screen.findByRole('button', { name: 'Create new version 1.1' }));

    await waitFor(() => {
      expect(screen.getByRole('button', { name: 'Save' })).toBeInTheDocument();
    });
    expect(screen.queryByRole('button', { name: 'Request publication' })).not.toBeInTheDocument();
  });
});
