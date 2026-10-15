/**
 * Тесты ProjectRulesSection. Порт из frontend/src/pages/ProjectRules.test.jsx
 * (4 ключевых сценария: load+save, frontmatter load, высота редактора,
 * collapsed generated section). Проверка пунктов меню Projects не относится
 * к этой секции и перенесена отдельно в Projects.test.tsx.
 */

import {
  afterEach, beforeEach, describe, expect, it, vi,
} from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { JSX } from 'react';

import { ProjectRulesSection } from './ProjectRulesSection';
import { apiRequest } from '@shared/api/request';

vi.mock('@shared/hooks/useCodingAgents', () => {
  const agents = [{ id: 'rules-agent', label: 'Backend agent', rules_template_supported: true }];
  return { useCodingAgents: () => ({ agents }) };
});

vi.mock('@shared/api/request', async () => {
  const actual = await vi.importActual<typeof import('@shared/api/request')>('@shared/api/request');
  return {
    ...actual,
    apiRequest: vi.fn(),
  };
});

vi.mock('@app/shell', () => ({
  HeaderActionsPortal: ({ children }: { children: JSX.Element | JSX.Element[] }) => <>{children}</>,
}));

vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    configureMonacoThemes: vi.fn(),
    getMonacoThemeName: vi.fn(() => 'vs'),
    useThemeMode: () => ({ isDark: false }),
  };
});

vi.mock('@monaco-editor/react', () => ({
  default: ({ value = '', onChange, height }: {
    value?: string;
    onChange?: (next: string) => void;
    height?: string;
  }) => (
    <textarea
      aria-label="Project rules editor"
      data-editor-height={height}
      value={value}
      onChange={(event) => onChange?.(event.target.value)}
    />
  ),
}));

function renderSection(projectId = 'project-1'): ReturnType<typeof render> {
  // embedded=true монтирует Save в HeaderActionsPortal (замокан как passthrough),
  // чтобы тест мог кликнуть по кнопке Save.
  return render(<ProjectRulesSection projectId={projectId} embedded />);
}

describe('ProjectRulesSection', () => {
  beforeEach(() => {
    vi.mocked(apiRequest).mockReset();
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('loads a project rules template using the backend agent identifier and label', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path: string) => {
      if (path === '/projects/project-1/rules') return {
        rules_bootstrap_markdown: '# Team rules', generated_repository_rules_markdown: '', resource_version: 1,
      };
      if (path === '/projects/project-1/rules/templates/rules-agent') return {
        template: '# Server template', target_file: 'SERVER_RULES.md',
      };
      throw new Error(`Unexpected API path: ${path}`);
    });
    renderSection();
    await screen.findByDisplayValue('# Team rules');
    const user = userEvent.setup();
    await user.click(screen.getByRole('button', { name: 'Load bootstrap template' }));
    await user.click(await screen.findByText('Backend agent bootstrap template'));

    expect(await screen.findByDisplayValue('# Server template')).toBeInTheDocument();
    expect(screen.getByText(/SERVER_RULES.md/)).toBeInTheDocument();
  });

  it('loads project rules and saves bootstrap template with generated repository rules preview', async () => {
    const user = userEvent.setup();
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: { method?: string }) => {
      if (path === '/projects/project-1/rules' && !options) {
        return {
          rules_bootstrap_markdown: '# Team rules',
          generated_repository_rules_markdown:
            '## Repository rules\n\n- main:\n  - main/AGENTS.md\n- backend:\n  - backend/AGENTS.md\n',
          resource_version: 7,
        };
      }
      if (path === '/projects/project-1/rules' && options?.method === 'PATCH') {
        return {
          rules_bootstrap_markdown: '# Updated team rules',
          generated_repository_rules_markdown:
            '## Repository rules\n\n- main:\n  - main/AGENTS.md\n- backend:\n  - backend/AGENTS.md\n',
          resource_version: 8,
        };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderSection();

    expect(await screen.findByDisplayValue('# Team rules')).toBeInTheDocument();

    const editor = screen.getByLabelText('Project rules editor');
    fireEvent.change(editor, { target: { value: '# Updated team rules' } });
    await user.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => {
      expect(apiRequest).toHaveBeenCalledWith('/projects/project-1/rules', {
        method: 'PATCH',
        body: {
          rules_bootstrap_markdown: '# Updated team rules',
          resource_version: 7,
        },
      });
    });

    expect(await screen.findByDisplayValue('# Updated team rules')).toBeInTheDocument();
    expect(
      screen.getByText(/At runtime, this section includes only repositories selected for the run/i),
    ).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /Show generated section/i }));
    expect(screen.getByText(/backend\/AGENTS\.md/)).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Bootstrap template' })).toBeInTheDocument();
  });

  it('loads markdown frontmatter into the bootstrap editor', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: { method?: string }) => {
      if (path === '/projects/project-1/rules' && !options) {
        return {
          rules_bootstrap_markdown:
            '---\nscope: project-rules\ntarget_agent: codex\nruntime_file: AGENTS.md\n---\n\n# Project rules\n',
          generated_repository_rules_markdown: '## Repository rules\n\n- main:\n  - main/AGENTS.md\n',
          resource_version: 3,
        };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderSection();

    expect(await screen.findByDisplayValue(/scope: project-rules/)).toBeInTheDocument();
    expect(screen.getByDisplayValue(/runtime_file: AGENTS\.md/)).toBeInTheDocument();
  });

  it('gives the bootstrap editor a stable visible height', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: { method?: string }) => {
      if (path === '/projects/project-1/rules' && !options) {
        return {
          rules_bootstrap_markdown: '# Team rules',
          generated_repository_rules_markdown: '## Repository rules\n\n- main:\n  - main/AGENTS.md\n',
          resource_version: 3,
        };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderSection();

    expect(await screen.findByLabelText('Project rules editor')).toHaveAttribute(
      'data-editor-height',
      '360px',
    );
  });

  it('keeps generated repository rules collapsed until opened', async () => {
    const user = userEvent.setup();
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: { method?: string }) => {
      if (path === '/projects/project-1/rules' && !options) {
        return {
          rules_bootstrap_markdown: '# Team rules',
          generated_repository_rules_markdown:
            '## Repository rules\n\n- main:\n  - main/AGENTS.md\n- backend:\n  - backend/AGENTS.md\n',
          resource_version: 3,
        };
      }
      throw new Error(`Unexpected API path: ${path}`);
    });

    renderSection();

    const toggle = await screen.findByRole('button', { name: /Show generated section/i });
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByText(/backend\/AGENTS\.md/)).not.toBeInTheDocument();

    await user.click(toggle);

    expect(screen.getByRole('button', { name: /Hide generated section/i })).toHaveAttribute(
      'aria-expanded',
      'true',
    );
    expect(screen.getByText(/backend\/AGENTS\.md/)).toBeInTheDocument();
  });
});
