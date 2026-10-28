/**
 * Тесты ProjectRulesSection. Порт из frontend/src/pages/ProjectRules.test.jsx
 * (4 ключевых сценария: load+save, frontmatter load, высота редактора,
 * collapsed generated section). Проверка пунктов меню Projects не относится
 * к этой секции и перенесена отдельно в Projects.test.tsx.
 */

import {
  afterEach, beforeEach, describe, expect, it, vi,
} from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { JSX } from 'react';
import i18n from 'i18next';

import { ProjectRulesSection } from './ProjectRulesSection';
import { apiRequest } from '@shared/api/request';
import en from '@shared/i18n/locales/en.json';
import ru from '@shared/i18n/locales/ru.json';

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

// Локальный monaco-бандл в jsdom не грузим: гейт обёрток открывается сразу
vi.mock('@shared/lib/monacoBootstrap', () => ({
  ensureMonaco: () => Promise.resolve({}),
  isMonacoReady: () => true,
}));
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
  beforeEach(async () => {
    vi.mocked(apiRequest).mockReset();
    await i18n.changeLanguage('en');
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it.each([['en', en.projectSettings], ['ru', ru.projectSettings]] as const)(
    'shows only the coding agent name in the selected template chip in %s',
    async (language, labels) => {
      await i18n.changeLanguage(language);
      vi.mocked(apiRequest).mockImplementation(async (path: string) => {
        if (path === '/projects/project-1/rules') {
          return { rules_bootstrap_markdown: '', generated_repository_rules_markdown: '', resource_version: 1 };
        }
        if (path.startsWith('/projects/project-1/rules/templates/')) {
          return { template: '# Agent rules', target_file: 'AGENTS.md' };
        }
        throw new Error(`Unexpected API path: ${path}`);
      });

      const user = userEvent.setup();
      const { container } = renderSection();
      await screen.findByLabelText('Project rules editor');

      for (const [label, agent] of [
        [labels.bootstrapTemplateClaude, 'Claude'],
        [labels.bootstrapTemplateQwen, 'Qwen'],
        [labels.bootstrapTemplateGigacode, 'Gigacode'],
        [labels.bootstrapTemplateCodex, 'Codex'],
        [labels.bootstrapTemplateOpencode, 'OpenCode'],
      ]) {
        await user.click(screen.getByRole('button', { name: labels.loadBootstrapTemplate }));
        await user.click(await screen.findByRole('menuitem', { name: label }));
        await waitFor(() => {
          expect(container.querySelector('.rule-template-chip')?.textContent).toBe(agent);
        });
      }
    },
  );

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

  it('ignores a saved rules response after switching to another project', async () => {
    let finishOldSave!: (value: {
      rules_bootstrap_markdown: string;
      generated_repository_rules_markdown: string;
      resource_version: number;
    }) => void;
    const oldSave = new Promise<{
      rules_bootstrap_markdown: string;
      generated_repository_rules_markdown: string;
      resource_version: number;
    }>((resolve) => { finishOldSave = resolve; });
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: { method?: string }) => {
      if (path === '/projects/project-1/rules' && options?.method === 'PATCH') return oldSave;
      if (path === '/projects/project-1/rules') return {
        rules_bootstrap_markdown: '# First project', generated_repository_rules_markdown: '', resource_version: 3,
      };
      if (path === '/projects/project-2/rules') return {
        rules_bootstrap_markdown: '# Second project', generated_repository_rules_markdown: '', resource_version: 10,
      };
      throw new Error(`Unexpected API path: ${path}`);
    });
    const onRulesSaved = vi.fn();
    const { rerender } = render(<ProjectRulesSection projectId="project-1" onRulesSaved={onRulesSaved} />);
    const editor = await screen.findByDisplayValue('# First project');
    fireEvent.change(editor, { target: { value: '# Changed first project' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(apiRequest).toHaveBeenCalledWith('/projects/project-1/rules', expect.objectContaining({ method: 'PATCH' })));

    rerender(<ProjectRulesSection projectId="project-2" onRulesSaved={onRulesSaved} />);
    expect(await screen.findByDisplayValue('# Second project')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Save' })).toBeEnabled();
    await act(async () => {
      finishOldSave({ rules_bootstrap_markdown: '# Changed first project', generated_repository_rules_markdown: '', resource_version: 4 });
      await oldSave;
    });
    expect(screen.getByDisplayValue('# Second project')).toBeInTheDocument();
    expect(onRulesSaved).not.toHaveBeenCalled();
  });

  it('keeps a fresh rules draft after switching away and back before an old save resolves', async () => {
    let finishOldSave!: (value: {
      rules_bootstrap_markdown: string;
      generated_repository_rules_markdown: string;
      resource_version: number;
    }) => void;
    const oldSave = new Promise<{
      rules_bootstrap_markdown: string;
      generated_repository_rules_markdown: string;
      resource_version: number;
    }>((resolve) => { finishOldSave = resolve; });
    let firstProjectLoads = 0;
    vi.mocked(apiRequest).mockImplementation(async (path: string, options?: { method?: string }) => {
      if (path === '/projects/project-1/rules' && options?.method === 'PATCH') return oldSave;
      if (path === '/projects/project-1/rules') {
        firstProjectLoads += 1;
        return {
          rules_bootstrap_markdown: firstProjectLoads === 1 ? '# First project' : '# Reopened project',
          generated_repository_rules_markdown: '', resource_version: 3,
        };
      }
      if (path === '/projects/project-2/rules') return {
        rules_bootstrap_markdown: '# Second project', generated_repository_rules_markdown: '', resource_version: 10,
      };
      throw new Error(`Unexpected API path: ${path}`);
    });
    const onRulesSaved = vi.fn();
    const { rerender } = render(<ProjectRulesSection projectId="project-1" onRulesSaved={onRulesSaved} />);
    fireEvent.change(await screen.findByDisplayValue('# First project'), { target: { value: '# Old saved draft' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(apiRequest).toHaveBeenCalledWith('/projects/project-1/rules', expect.objectContaining({ method: 'PATCH' })));

    rerender(<ProjectRulesSection projectId="project-2" onRulesSaved={onRulesSaved} />);
    await screen.findByDisplayValue('# Second project');
    rerender(<ProjectRulesSection projectId="project-1" onRulesSaved={onRulesSaved} />);
    fireEvent.change(await screen.findByDisplayValue('# Reopened project'), { target: { value: '# Fresh unsaved draft' } });
    await act(async () => {
      finishOldSave({ rules_bootstrap_markdown: '# Old saved draft', generated_repository_rules_markdown: '', resource_version: 4 });
      await oldSave;
    });

    expect(screen.getByDisplayValue('# Fresh unsaved draft')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Save' })).toBeEnabled();
    expect(onRulesSaved).toHaveBeenCalledWith('project-1', 3, 4);
  });
});
