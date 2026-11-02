import { act, fireEvent, render, renderHook, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import i18n from 'i18next';
import { Modal } from 'antd';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import ru from '@shared/i18n/locales/ru.json';
import en from '@shared/i18n/locales/en.json';
import { message } from '@shared/index';
import { ProjectSettingsPage } from './ProjectSettingsPage';
import { useProjectSettings } from '../hooks/useProjectSettings';
import { getProjectRules, loadProjectSettings, resetProjectPublicationTemplates, updateProject, updateProjectPublicationTemplates, updateProjectCommitSettings, updateProjectRules } from '../api';
import type { Project } from '../../projects/api/projectsApi';

let currentUser: { permissions: { project_settings_edit: boolean } } = {
  permissions: { project_settings_edit: true },
};

vi.mock('../api', async () => ({ ...await vi.importActual<typeof import('../api')>('../api'),
  loadProjectSettings: vi.fn(), resetProjectPublicationTemplates: vi.fn(), updateProjectPublicationTemplates: vi.fn(),
  updateProject: vi.fn(), updateProjectCommitSettings: vi.fn(),
  getProjectRules: vi.fn(), updateProjectRules: vi.fn() }));
vi.mock('@app/shell', () => ({ HeaderActionsPortal: ({ children }: { children: React.ReactNode }) => <>{children}</> }));
vi.mock('@shared/index', async () => ({ ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  useAuth: () => ({ user: currentUser }), canUseBenchmark: () => false,
  configureMonacoThemes: vi.fn(), getMonacoThemeName: () => 'vs', useThemeMode: () => ({ isDark: false }),
  message: { success: vi.fn(), errorFrom: vi.fn() } }));
vi.mock('./ProjectWebhooksSection', () => ({
  ProjectWebhooksSection: ({ readOnly }: { readOnly: boolean }) =>
    <div data-testid="project-webhooks-section" data-read-only={String(readOnly)} />,
}));
// Локальный monaco-бандл в jsdom не грузим: гейт обёрток открывается сразу
vi.mock('@shared/lib/monacoBootstrap', () => ({
  ensureMonaco: () => Promise.resolve({}),
  isMonacoReady: () => true,
}));
vi.mock('@monaco-editor/react', () => ({ default: ({ value = '', onChange, 'aria-label': label }: {
  value?: string; onChange?: (value: string) => void; 'aria-label'?: string;
}) => <textarea aria-label={label} value={value} onChange={(event) => onChange?.(event.target.value)} /> }));

const stored = { publish_commit_message_template: 'stored commit', publish_pr_title_template: 'stored title',
  publish_pr_body_template: 'stored body', human_approval_commit_message_template: 'stored approval',
  takeover_snapshot_commit_message_template: 'stored takeover', failure_snapshot_commit_message_template: 'stored failure' };
const defaults = { publish_commit_message_template: 'default commit', publish_pr_title_template: 'default title',
  publish_pr_body_template: 'default body', human_approval_commit_message_template: 'default approval',
  takeover_snapshot_commit_message_template: 'default takeover', failure_snapshot_commit_message_template: 'default failure' };
function response(values: typeof stored, flag: boolean) { return { ...values,
  publish_commit_message_is_default: flag, publish_pr_title_is_default: flag,
  publish_pr_body_is_default: flag, human_approval_commit_message_is_default: flag,
  takeover_snapshot_commit_message_is_default: flag, failure_snapshot_commit_message_is_default: flag }; }
function loaded(values = stored, flag = false) { return { project: { id: 'project-a', name: 'Project A', resource_version: 3, repositories: [] },
  commitSettings: { gate_commit_identity_mode: 'technical' as const, resource_version: 3 },
  scmProviders: [], templates: response(values, flag), defaultFlags: {
    publish_commit_message_template: flag, publish_pr_title_template: flag,
    publish_pr_body_template: flag, human_approval_commit_message_template: flag,
    takeover_snapshot_commit_message_template: flag, failure_snapshot_commit_message_template: flag } }; }
function deferred<T>() { let resolve!: (value: T) => void;
  const promise = new Promise<T>((yes) => { resolve = yes; }); return { promise, resolve }; }
function navItem(label: string) {
  return within(document.querySelector('.settings-subnav') as HTMLElement).getByText(label);
}
function restoreButton() { return screen.getByRole('button', { name: new RegExp(en.projectSettings.restoreAllTemplates) }); }
function page() { return render(<MemoryRouter initialEntries={['/projects/project-a/settings']}><Routes>
  <Route path="/projects/:projectId/settings" element={<ProjectSettingsPage />} />
</Routes></MemoryRouter>); }

beforeEach(async () => { vi.clearAllMocks(); await i18n.changeLanguage('en');
  currentUser = { permissions: { project_settings_edit: true } };
  vi.mocked(loadProjectSettings).mockResolvedValue(loaded()); });
afterEach(() => { Modal.destroyAll(); });

it('shows project webhooks in project settings navigation', async () => {
  page();
  await screen.findByLabelText(en.projectSettings.commitMessageTemplate);
  expect(navItem(en.projectSettings.sectionWebhooks)).toBeInTheDocument();
});

it('shows external gates to a team user who can edit project settings without platform settings access', async () => {
  page();
  await screen.findByLabelText(en.projectSettings.commitMessageTemplate);
  expect(navItem(en.projectSettings.sectionExternalGates)).toBeInTheDocument();
});

it('shows only read-only webhooks when project settings cannot be edited', () => {
  currentUser = { permissions: { project_settings_edit: false } };
  page();

  expect(navItem(en.projectSettings.sectionWebhooks)).toBeInTheDocument();
  expect(screen.getByTestId('project-webhooks-section')).toHaveAttribute('data-read-only', 'true');
  expect(screen.queryByText(en.projectSettings.sectionRepositories)).not.toBeInTheDocument();
  expect(loadProjectSettings).not.toHaveBeenCalled();
});

describe('commit settings authorship', () => {
  it.each([['en', en.projectSettings], ['ru', ru.projectSettings]] as const)(
    'shows the outer and inner navigation in %s with technical selected', async (language, labels) => {
      await i18n.changeLanguage(language);
      page();
      expect(await screen.findByLabelText(labels.commitMessageTemplate)).toBeInTheDocument();
      expect(navItem(labels.sectionCommitTemplates)).toBeInTheDocument();
      expect(screen.getByRole('tab', { name: labels.commitTemplatesTab })).toBeInTheDocument();
      fireEvent.click(screen.getByRole('tab', { name: labels.commitAuthorshipTab }));
      expect(screen.getByRole('radio', { name: labels.commitIdentityTechnical })).toBeChecked();
      expect(screen.getByRole('button', { name: /Save|Сохранить/ })).toBeDisabled();
      expect(screen.queryByRole('button', { name: labels.restoreAllTemplates })).not.toBeInTheDocument();
      expect(screen.getByText(labels.commitIdentityAutomaticHelp)).toBeInTheDocument();
      expect(screen.getByRole('link', { name: labels.commitIdentitySettingsLink }))
        .toHaveAttribute('href', '/settings?section=git');
      expect(screen.getByText(labels.commitIdentityDefaultsHelp)).toBeInTheDocument();
    },
  );

  it('places the visible settings inside the selected tab panel', async () => {
    page();
    await screen.findByLabelText(en.projectSettings.commitMessageTemplate);
    expect(within(screen.getByRole('tabpanel', { name: en.projectSettings.commitTemplatesTab }))
      .getByLabelText(en.projectSettings.commitMessageTemplate))
      .toBeInTheDocument();
    fireEvent.click(screen.getByRole('tab', { name: en.projectSettings.commitAuthorshipTab }));
    expect(within(screen.getByRole('tabpanel', { name: en.projectSettings.commitAuthorshipTab })).getByRole('radio', {
      name: en.projectSettings.commitIdentityTechnical,
    })).toBeChecked();
  });

  it('rejects mismatched project and commit versions before a repository save', async () => {
    vi.mocked(loadProjectSettings).mockResolvedValue({
      ...loaded(),
      project: { ...loaded().project, repositories: [{ alias: 'main', repo_url: 'stale.git' }] },
      commitSettings: { gate_commit_identity_mode: 'platform_user', resource_version: 4 },
    });
    const { result } = renderHook(() => useProjectSettings('project-a'));
    await waitFor(() => expect(result.current.loading).toBe(false));
    await act(async () => result.current.saveRepositories({ repositories: [{ repo_url: 'stale.git' }] }));
    expect(message.errorFrom).toHaveBeenCalledWith(expect.any(Error), en.projectSettings.failedLoadSettings);
    expect(result.current.project).toBeNull();
    expect(updateProject).not.toHaveBeenCalled();
  });

  it('loads saved platform mode and keeps a separate Save for authorship', async () => {
    vi.mocked(loadProjectSettings).mockResolvedValue({ ...loaded(), commitSettings: {
      gate_commit_identity_mode: 'platform_user', resource_version: 7 },
      project: { ...loaded().project, resource_version: 7 } });
    vi.mocked(updateProjectCommitSettings).mockResolvedValue({ gate_commit_identity_mode: 'technical', resource_version: 8 });
    page();
    await screen.findByLabelText(en.projectSettings.commitMessageTemplate);
    fireEvent.click(screen.getByRole('tab', { name: en.projectSettings.commitAuthorshipTab }));
    expect(screen.getByRole('radio', { name: en.projectSettings.commitIdentityPlatformUser })).toBeChecked();
    fireEvent.click(screen.getByRole('radio', { name: en.projectSettings.commitIdentityTechnical }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(updateProjectCommitSettings).toHaveBeenCalledWith('project-a', {
      gate_commit_identity_mode: 'technical', resource_version: 7,
    }));
    expect(updateProjectPublicationTemplates).not.toHaveBeenCalled();
  });

  it('shows the persisted platform mode after saving and remounting settings', async () => {
    let persistedMode: 'technical' | 'platform_user' = 'technical';
    let persistedVersion = 3;
    vi.mocked(loadProjectSettings).mockImplementation(async () => ({
      ...loaded(),
      project: { ...loaded().project, resource_version: persistedVersion },
      commitSettings: {
        gate_commit_identity_mode: persistedMode,
        resource_version: persistedVersion,
      },
    }));
    vi.mocked(updateProjectCommitSettings).mockImplementation(async (_projectId, payload) => {
      persistedMode = payload.gate_commit_identity_mode;
      persistedVersion = payload.resource_version + 1;
      return { gate_commit_identity_mode: persistedMode, resource_version: persistedVersion };
    });

    const firstMount = page();
    await screen.findByLabelText(en.projectSettings.commitMessageTemplate);
    fireEvent.click(screen.getByRole('tab', { name: en.projectSettings.commitAuthorshipTab }));
    fireEvent.click(screen.getByRole('radio', { name: en.projectSettings.commitIdentityPlatformUser }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(updateProjectCommitSettings).toHaveBeenCalledWith('project-a', {
      gate_commit_identity_mode: 'platform_user', resource_version: 3,
    }));
    await waitFor(() => expect(message.success).toHaveBeenCalledWith(en.projectSettings.commitSettingsSaved));

    firstMount.unmount();
    page();
    await screen.findByLabelText(en.projectSettings.commitMessageTemplate);
    fireEvent.click(screen.getByRole('tab', { name: en.projectSettings.commitAuthorshipTab }));
    expect(screen.getByRole('radio', { name: en.projectSettings.commitIdentityPlatformUser })).toBeChecked();
    expect(loadProjectSettings).toHaveBeenCalledTimes(2);
  });

  it('keeps authorship mode when templates are reset', async () => {
    vi.mocked(resetProjectPublicationTemplates).mockResolvedValue(response(defaults, true));
    page();
    await screen.findByLabelText(en.projectSettings.commitMessageTemplate);
    fireEvent.click(screen.getByRole('tab', { name: en.projectSettings.commitAuthorshipTab }));
    fireEvent.click(screen.getByRole('radio', { name: en.projectSettings.commitIdentityPlatformUser }));
    fireEvent.click(screen.getByRole('tab', { name: en.projectSettings.commitTemplatesTab }));
    fireEvent.click(restoreButton());
    fireEvent.click(await screen.findByRole('button', { name: 'OK' }));
    await waitFor(() => expect(resetProjectPublicationTemplates).toHaveBeenCalledTimes(1));
    fireEvent.click(screen.getByRole('tab', { name: en.projectSettings.commitAuthorshipTab }));
    expect(screen.getByRole('radio', { name: en.projectSettings.commitIdentityPlatformUser })).toBeChecked();
    expect(updateProjectCommitSettings).not.toHaveBeenCalled();
  });

  it('retains the authorship draft when saving fails', async () => {
    vi.mocked(updateProjectCommitSettings).mockRejectedValue(new Error('conflict'));
    page();
    await screen.findByLabelText(en.projectSettings.commitMessageTemplate);
    fireEvent.click(screen.getByRole('tab', { name: en.projectSettings.commitAuthorshipTab }));
    fireEvent.click(screen.getByRole('radio', { name: en.projectSettings.commitIdentityPlatformUser }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(message.errorFrom).toHaveBeenCalled());
    expect(screen.getByRole('radio', { name: en.projectSettings.commitIdentityPlatformUser })).toBeChecked();
  });

  it('ignores an old authorship response after project switch', async () => {
    const pending = deferred<{ gate_commit_identity_mode: 'platform_user'; resource_version: number }>();
    vi.mocked(updateProjectCommitSettings).mockReturnValue(pending.promise);
    vi.mocked(loadProjectSettings).mockImplementation(async (id) => id === 'project-a' ? loaded() : {
      ...loaded(), project: { ...loaded().project, id: 'project-b', resource_version: 10 },
      commitSettings: { gate_commit_identity_mode: 'technical', resource_version: 10 },
    });
    const { result, rerender } = renderHook(({ id }) => useProjectSettings(id), { initialProps: { id: 'project-a' } });
    await waitFor(() => expect(result.current.project?.resource_version).toBe(3));
    act(() => result.current.setCommitIdentityMode('platform_user'));
    act(() => { void result.current.saveCommitSettings(); });
    rerender({ id: 'project-b' });
    await waitFor(() => expect(result.current.project?.id).toBe('project-b'));
    await act(async () => pending.resolve({ gate_commit_identity_mode: 'platform_user', resource_version: 4 }));
    expect(result.current.commitIdentityMode).toBe('technical');
    expect(result.current.project?.resource_version).toBe(10);
  });

  it('uses the new resource version for a repository save immediately after authorship', async () => {
    vi.mocked(updateProjectCommitSettings).mockResolvedValue({ gate_commit_identity_mode: 'platform_user', resource_version: 4 });
    vi.mocked(updateProject).mockResolvedValue({ ...loaded().project, resource_version: 5 });
    const { result } = renderHook(() => useProjectSettings('project-a'));
    await waitFor(() => expect(result.current.project?.resource_version).toBe(3));
    act(() => result.current.setCommitIdentityMode('platform_user'));
    await act(async () => result.current.saveCommitSettings());
    await act(async () => result.current.saveRepositories({ repositories: [] }));
    expect(updateProject).toHaveBeenCalledWith('project-a', expect.objectContaining({ resource_version: 4 }));
  });

  it('uses the version from a saved rules edit when saving authorship in the same page', async () => {
    vi.mocked(getProjectRules).mockResolvedValue({
      rules_bootstrap_markdown: '# Existing rules',
      generated_repository_rules_markdown: '',
      resource_version: 3,
    });
    vi.mocked(updateProjectRules).mockResolvedValue({
      rules_bootstrap_markdown: '# Updated rules',
      generated_repository_rules_markdown: '',
      resource_version: 4,
    });
    vi.mocked(updateProjectCommitSettings).mockImplementation(async (_projectId, payload) => {
      if (payload.resource_version !== 4) throw new Error('resource_version conflict');
      return { gate_commit_identity_mode: payload.gate_commit_identity_mode, resource_version: 5 };
    });

    page();
    await screen.findByLabelText(en.projectSettings.commitMessageTemplate);
    fireEvent.click(navItem(en.projectSettings.sectionProjectRules));
    await screen.findByDisplayValue('# Existing rules');
    fireEvent.change(screen.getByDisplayValue('# Existing rules'), { target: { value: '# Updated rules' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(updateProjectRules).toHaveBeenCalledWith('project-a', {
      rules_bootstrap_markdown: '# Updated rules', resource_version: 3,
    }));
    await waitFor(() => expect(message.success).toHaveBeenCalledWith(en.projectSettings.rulesSaved));

    fireEvent.click(navItem(en.projectSettings.sectionCommitTemplates));
    fireEvent.click(screen.getByRole('tab', { name: en.projectSettings.commitAuthorshipTab }));
    fireEvent.click(screen.getByRole('radio', { name: en.projectSettings.commitIdentityPlatformUser }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(updateProjectCommitSettings).toHaveBeenCalled());
    expect(vi.mocked(updateProjectCommitSettings).mock.calls[0]?.[1].resource_version).toBe(4);
    expect(message.errorFrom).not.toHaveBeenCalled();
  });

  it('uses a pending rules save version after leaving the rules section', async () => {
    const pendingRulesSave = deferred<{
      rules_bootstrap_markdown: string;
      generated_repository_rules_markdown: string;
      resource_version: number;
    }>();
    vi.mocked(getProjectRules).mockResolvedValue({
      rules_bootstrap_markdown: '# Existing rules', generated_repository_rules_markdown: '', resource_version: 3,
    });
    vi.mocked(updateProjectRules).mockReturnValue(pendingRulesSave.promise);
    vi.mocked(updateProjectCommitSettings).mockImplementation(async (_projectId, payload) => {
      if (payload.resource_version !== 4) throw new Error('resource_version conflict');
      return { gate_commit_identity_mode: payload.gate_commit_identity_mode, resource_version: 5 };
    });

    page();
    await screen.findByLabelText(en.projectSettings.commitMessageTemplate);
    fireEvent.click(navItem(en.projectSettings.sectionProjectRules));
    await screen.findByDisplayValue('# Existing rules');
    fireEvent.change(screen.getByDisplayValue('# Existing rules'), { target: { value: '# Updated rules' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(updateProjectRules).toHaveBeenCalled());

    fireEvent.click(navItem(en.projectSettings.sectionCommitTemplates));
    fireEvent.click(screen.getByRole('tab', { name: en.projectSettings.commitAuthorshipTab }));
    await act(async () => {
      pendingRulesSave.resolve({
        rules_bootstrap_markdown: '# Updated rules', generated_repository_rules_markdown: '', resource_version: 4,
      });
      await pendingRulesSave.promise;
    });
    expect(message.success).not.toHaveBeenCalledWith(en.projectSettings.rulesSaved);

    fireEvent.click(screen.getByRole('radio', { name: en.projectSettings.commitIdentityPlatformUser }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(updateProjectCommitSettings).toHaveBeenCalled());
    expect(vi.mocked(updateProjectCommitSettings).mock.calls[0]?.[1].resource_version).toBe(4);
    expect(message.errorFrom).not.toHaveBeenCalled();
  });

  it('does not advance stale project data with a rules version from a separate edit', async () => {
    const { result } = renderHook(() => useProjectSettings('project-a'));
    await waitFor(() => expect(result.current.project?.resource_version).toBe(3));
    act(() => result.current.onRulesSaved('project-a', 4, 5));
    expect(result.current.project?.resource_version).toBe(3);
  });

  it('ignores a rules save response from the previous project', async () => {
    vi.mocked(loadProjectSettings).mockImplementation(async (id) => id === 'project-a' ? loaded() : {
      ...loaded(), project: { ...loaded().project, id: 'project-b', resource_version: 10 },
      commitSettings: { gate_commit_identity_mode: 'technical', resource_version: 10 },
    });
    const { result, rerender } = renderHook(({ id }) => useProjectSettings(id), { initialProps: { id: 'project-a' } });
    await waitFor(() => expect(result.current.project?.resource_version).toBe(3));
    rerender({ id: 'project-b' });
    await waitFor(() => expect(result.current.project?.id).toBe('project-b'));
    act(() => result.current.onRulesSaved('project-a', 3, 4));
    expect(result.current.project?.resource_version).toBe(10);
  });

  it('keeps a newer resource version when an earlier reload finishes late', async () => {
    const oldReload = deferred<ReturnType<typeof loaded>>();
    vi.mocked(loadProjectSettings).mockResolvedValueOnce(loaded()).mockReturnValueOnce(oldReload.promise);
    vi.mocked(updateProjectCommitSettings).mockResolvedValue({ gate_commit_identity_mode: 'platform_user', resource_version: 4 });
    const { result } = renderHook(() => useProjectSettings('project-a'));
    await waitFor(() => expect(result.current.project?.resource_version).toBe(3));
    let reload!: Promise<void>;
    act(() => { reload = result.current.reload('project-a'); });
    act(() => result.current.setCommitIdentityMode('platform_user'));
    await act(async () => result.current.saveCommitSettings());
    await act(async () => { oldReload.resolve(loaded()); await reload; });
    expect(result.current.project?.resource_version).toBe(4);
    expect(result.current.commitIdentityMode).toBe('platform_user');
  });
});

describe('publication template reset', () => {
  it('shows a separate failure snapshot commit template', async () => {
    page();
    expect(await screen.findByLabelText('Failure snapshot commit message'))
      .toHaveValue('stored failure');
    const details = screen.getByTestId('template-variables-failure_snapshot_commit_message_template');
    fireEvent.click(within(details).getByText(en.projectSettings.templateVariables));
    expect(within(details).getByText('${snapshot.operation_id}')).toBeInTheDocument();
    expect(within(details).getByText('${repository.alias}')).toBeInTheDocument();
    expect(within(details).getByText('${env["KEY"]}')).toBeInTheDocument();
  });
  it('shows the takeover template and its usage hint', async () => {
    page();
    expect(await screen.findByLabelText(en.projectSettings.takeoverSnapshotCommitTemplate))
      .toHaveValue('stored takeover');
    expect(screen.getByText(en.projectSettings.takeoverSnapshotCommitTemplateHint)).toBeInTheDocument();
  });
  it('shows the available variables for each template', async () => {
    page();
    await screen.findByLabelText(en.projectSettings.commitMessageTemplate);
    const scopes = [
      ['publish_commit_message_template', false, false, false],
      ['human_approval_commit_message_template', true, true, false],
      ['takeover_snapshot_commit_message_template', true, false, true],
      ['publish_pr_title_template', false, false, false],
      ['publish_pr_body_template', false, false, false],
    ] as const;
    for (const [name, hasGate, hasApprover, hasTakeover] of scopes) {
      const details = screen.getByTestId(`template-variables-${name}`);
      fireEvent.click(within(details).getByText(en.projectSettings.templateVariables));
      expect(details).toHaveAttribute('open');
      for (const path of ['${run.id}', '${run.work_branch}', '${env["KEY"]}', '${step["node-id"]["field"]}']) {
        expect(within(details).getByText(path)).toBeInTheDocument();
      }
      expect(Boolean(within(details).queryByText('${gate.id}'))).toBe(hasGate);
      expect(Boolean(within(details).queryByText('${approver.username}'))).toBe(hasApprover);
      expect(Boolean(within(details).queryByText('${takeover.username}'))).toBe(hasTakeover);
    }
  });
  it.each([
    ['ru', ru.projectSettings],
    ['en', en.projectSettings],
  ] as const)('renders all reset texts in %s', async (language, translations) => {
    await i18n.changeLanguage(language);
    vi.mocked(resetProjectPublicationTemplates)
      .mockRejectedValueOnce(new Error('failed'))
      .mockResolvedValueOnce(response(defaults, true));
    page();
    const editor = await screen.findByLabelText(translations.commitMessageTemplate);
    fireEvent.change(editor, { target: { value: 'draft' } });
    const button = screen.getByRole('button', { name: translations.restoreAllTemplates });
    fireEvent.click(button);
    expect(await screen.findByText(translations.restoreAllTemplatesConfirm)).toBeInTheDocument();
    expect(screen.getByText(translations.restoreAllTemplatesDraftWarning)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'OK' }));
    await waitFor(() => expect(message.errorFrom).toHaveBeenCalledWith(
      expect.any(Error), translations.failedRestoreTemplates));
    await waitFor(() => expect(button).toBeEnabled());
    fireEvent.click(button);
    fireEvent.click(await screen.findByRole('button', { name: 'OK' }));
    await waitFor(() => expect(message.success).toHaveBeenCalledWith(translations.templatesRestored));
  });
  it('disables restore for packaged defaults', async () => {
    vi.mocked(loadProjectSettings).mockResolvedValue(loaded(defaults, true));
    page();
    expect(await screen.findByRole('button', { name: 'Restore all default templates' })).toBeDisabled();
  });

  it('names all six templates, cancels without a request, then restores', async () => {
    vi.mocked(resetProjectPublicationTemplates).mockResolvedValue(response(defaults, true));
    page();
    const button = await screen.findByRole('button', { name: 'Restore all default templates' });
    await waitFor(() => expect(button).toBeEnabled());
    fireEvent.click(button);
    expect(await screen.findByText(en.projectSettings.restoreAllTemplatesConfirm)).toBeInTheDocument();
    expect(resetProjectPublicationTemplates).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(resetProjectPublicationTemplates).not.toHaveBeenCalled();
    fireEvent.click(button);
    fireEvent.click(screen.getByRole('button', { name: 'OK' }));
    await waitFor(() => expect(resetProjectPublicationTemplates).toHaveBeenCalledWith('project-a'));
    await waitFor(() => expect(screen.getByLabelText(en.projectSettings.commitMessageTemplate)).toHaveValue('default commit'));
    expect(screen.getByLabelText(en.projectSettings.takeoverSnapshotCommitTemplate)).toHaveValue('default takeover');
    expect(screen.getByLabelText(en.projectSettings.failureSnapshotCommitTemplate)).toHaveValue('default failure');
    expect(message.success).toHaveBeenCalledWith(en.projectSettings.templatesRestored);
  });

  it('warns about unsaved edits and keeps them on failure', async () => {
    vi.mocked(resetProjectPublicationTemplates).mockRejectedValue(new Error('failure'));
    page();
    const editor = await screen.findByLabelText(en.projectSettings.commitMessageTemplate);
    fireEvent.change(editor, { target: { value: 'new draft' } });
    fireEvent.click(screen.getByRole('button', { name: 'Restore all default templates' }));
    expect(await screen.findByText('Unsaved changes in the editors will also be lost.')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'OK' }));
    await waitFor(() => expect(resetProjectPublicationTemplates).toHaveBeenCalled());
    expect(editor).toHaveValue('new draft');
    await waitFor(() => expect(message.errorFrom).toHaveBeenCalledWith(
      expect.any(Error), en.projectSettings.failedRestoreTemplates));
  });

  it('disables save and restore while reset is pending', async () => {
    const pending = deferred<Record<string, unknown>>();
    vi.mocked(resetProjectPublicationTemplates).mockReturnValue(pending.promise);
    page();
    const button = await screen.findByRole('button', { name: 'Restore all default templates' });
    await waitFor(() => expect(button).toBeEnabled());
    fireEvent.click(button);
    fireEvent.click(await screen.findByRole('button', { name: 'OK' }));
    await waitFor(() => expect(button).toBeDisabled());
    expect(screen.getByRole('button', { name: /Save/ })).toBeDisabled();
    await act(async () => pending.resolve(response(defaults, true)));
  });

  it('keeps restore available while an unrelated repository save is pending', async () => {
    const repositorySave = deferred<Project>();
    vi.mocked(loadProjectSettings).mockResolvedValue({ ...loaded(),
      project: { id: 'project-a', name: 'Project A', resource_version: 3, scm_provider_id: 'scm-1',
        repositories: [{ alias: 'main', repo_url: 'https://github.com/acme/a.git', default_branch: 'main' }] },
      scmProviders: [{ id: 'scm-1', name: 'GitHub', enabled: true,
        scm_provider: 'github', api_base_url: 'https://api.github.com' }] });
    vi.mocked(updateProject).mockReturnValue(repositorySave.promise);
    page();
    await waitFor(() => expect(restoreButton()).toBeEnabled());
    fireEvent.click(navItem(en.projectSettings.sectionRepositories));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(updateProject).toHaveBeenCalled());
    fireEvent.click(navItem(en.projectSettings.sectionCommitTemplates));
    // Сброс шаблонов блокируется только своей операцией, а не общим флагом saving.
    expect(restoreButton()).toBeEnabled();
    await act(async () => { repositorySave.resolve({ id: 'project-a', name: 'Project A', repositories: [] }); });
    expect(restoreButton()).toBeEnabled();
  });

  it('shows reset progress on the restore button and not on save', async () => {
    const pending = deferred<Record<string, unknown>>();
    vi.mocked(resetProjectPublicationTemplates).mockReturnValue(pending.promise);
    page();
    await waitFor(() => expect(restoreButton()).toBeEnabled());
    fireEvent.click(restoreButton());
    fireEvent.click(await screen.findByRole('button', { name: 'OK' }));
    await new Promise((r) => setTimeout(r, 200));
    await waitFor(() => expect(restoreButton()).toHaveClass('ant-btn-loading'));
    expect(screen.getByRole('button', { name: /Save/ })).not.toHaveClass('ant-btn-loading');
    await act(async () => pending.resolve(response(defaults, true)));
  });

  it('disables restore while a save is pending', async () => {
    const pending = deferred<Record<string, unknown>>();
    vi.mocked(updateProjectPublicationTemplates).mockReturnValue(pending.promise);
    page();
    const restore = await screen.findByRole('button', { name: 'Restore all default templates' });
    await waitFor(() => expect(restore).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(updateProjectPublicationTemplates).toHaveBeenCalledWith('project-a', stored));
    expect(restore).toBeDisabled();
    await act(async () => pending.resolve(response(stored, false)));
  });
});

describe('pending operation responses', () => {
  it('preserves a newer takeover editor value after reset succeeds', async () => {
    const pending = deferred<Record<string, unknown>>();
    vi.mocked(resetProjectPublicationTemplates).mockReturnValue(pending.promise);
    const { result } = renderHook(() => useProjectSettings('project-a'));
    await waitFor(() => expect(result.current.form.getFieldValue('takeover_snapshot_commit_message_template'))
      .toBe('stored takeover'));
    let operation!: Promise<void>;
    act(() => { operation = result.current.resetTemplates(); });
    act(() => result.current.form.setFieldValue('takeover_snapshot_commit_message_template', 'new takeover draft'));
    await act(async () => { pending.resolve(response(defaults, true)); await operation; });
    expect(result.current.form.getFieldValue('takeover_snapshot_commit_message_template'))
      .toBe('new takeover draft');
    expect(result.current.defaultFlags.takeover_snapshot_commit_message_template).toBe(true);
    expect(result.current.hasUnsavedTemplateChanges()).toBe(true);
  });
  it('preserves newer edits on reset success', async () => {
    const pending = deferred<Record<string, unknown>>();
    vi.mocked(resetProjectPublicationTemplates).mockReturnValue(pending.promise);
    const { result } = renderHook(() => useProjectSettings('project-a'));
    await waitFor(() => expect(result.current.form.getFieldValue('publish_commit_message_template')).toBe('stored commit'));
    let operation!: Promise<void>;
    act(() => { operation = result.current.resetTemplates(); });
    act(() => result.current.form.setFieldValue('publish_commit_message_template', 'new draft'));
    await act(async () => { pending.resolve(response(defaults, true)); await operation; });
    expect(result.current.form.getFieldValue('publish_commit_message_template')).toBe('new draft');
    expect(result.current.defaultFlags.publish_commit_message_template).toBe(true);
    expect(result.current.hasUnsavedTemplateChanges()).toBe(true);
  });

  it('sends all six fields and preserves newer edits on save success', async () => {
    const pending = deferred<Record<string, unknown>>();
    vi.mocked(updateProjectPublicationTemplates).mockReturnValue(pending.promise);
    const { result } = renderHook(() => useProjectSettings('project-a'));
    await waitFor(() => expect(result.current.form.getFieldValue('publish_commit_message_template')).toBe('stored commit'));
    let operation!: Promise<void>;
    act(() => { operation = result.current.saveTemplates(stored); });
    act(() => result.current.form.setFieldValue('takeover_snapshot_commit_message_template', 'new takeover draft'));
    await act(async () => { pending.resolve(response(stored, false)); await operation; });
    expect(updateProjectPublicationTemplates).toHaveBeenCalledWith('project-a', stored);
    expect(result.current.form.getFieldValue('takeover_snapshot_commit_message_template')).toBe('new takeover draft');
    expect(result.current.hasUnsavedTemplateChanges()).toBe(true);
  });

  it('ignores an old project response after navigation', async () => {
    const pending = deferred<Record<string, unknown>>();
    vi.mocked(updateProjectPublicationTemplates).mockReturnValue(pending.promise);
    vi.mocked(loadProjectSettings).mockImplementation(async (id) => id === 'project-a' ? loaded() : loaded(defaults, true));
    const { result, rerender } = renderHook(({ id }) => useProjectSettings(id), { initialProps: { id: 'project-a' } });
    await waitFor(() => expect(result.current.form.getFieldValue('publish_commit_message_template')).toBe('stored commit'));
    act(() => { void result.current.saveTemplates(stored); });
    rerender({ id: 'project-b' });
    await waitFor(() => expect(result.current.form.getFieldValue('publish_commit_message_template')).toBe('default commit'));
    await act(async () => pending.resolve(response(stored, false)));
    expect(result.current.form.getFieldValue('publish_commit_message_template')).toBe('default commit');
    expect(result.current.defaultFlags.publish_commit_message_template).toBe(true);
  });

  it('ignores reset success after navigation and clears pending state for the new project', async () => {
    const pending = deferred<Record<string, unknown>>();
    vi.mocked(resetProjectPublicationTemplates).mockReturnValue(pending.promise);
    vi.mocked(loadProjectSettings).mockImplementation(async (id) => id === 'project-a' ? loaded() : loaded(defaults, true));
    const { result, rerender } = renderHook(({ id }) => useProjectSettings(id), { initialProps: { id: 'project-a' } });
    await waitFor(() => expect(result.current.form.getFieldValue('publish_commit_message_template')).toBe('stored commit'));
    act(() => { void result.current.resetTemplates(); });
    expect(result.current.templateOperationPending).toBe(true);
    rerender({ id: 'project-b' });
    await waitFor(() => expect(result.current.form.getFieldValue('publish_commit_message_template')).toBe('default commit'));
    await act(async () => pending.resolve(response(defaults, true)));
    expect(result.current.templateOperationPending).toBe(false);
    expect(result.current.form.getFieldValue('publish_commit_message_template')).toBe('default commit');
    expect(message.success).not.toHaveBeenCalled();
  });

  it('does not notify after the settings component is disposed', async () => {
    const pending = deferred<Record<string, unknown>>();
    vi.mocked(resetProjectPublicationTemplates).mockReturnValue(pending.promise);
    const { result, unmount } = renderHook(() => useProjectSettings('project-a'));
    await waitFor(() => expect(result.current.form.getFieldValue('publish_commit_message_template')).toBe('stored commit'));
    act(() => { void result.current.resetTemplates(); });
    unmount();
    await act(async () => pending.resolve(response(defaults, true)));
    expect(message.success).not.toHaveBeenCalled();
  });

  it('does not notify after a pending save is disposed', async () => {
    const pending = deferred<Record<string, unknown>>();
    vi.mocked(updateProjectPublicationTemplates).mockReturnValue(pending.promise);
    const { result, unmount } = renderHook(() => useProjectSettings('project-a'));
    await waitFor(() => expect(result.current.form.getFieldValue('publish_commit_message_template')).toBe('stored commit'));
    act(() => { void result.current.saveTemplates(stored); });
    unmount();
    await act(async () => pending.resolve(response(stored, false)));
    expect(message.success).not.toHaveBeenCalled();
  });

  it('keeps a reset pending when the interface language changes', async () => {
    const pending = deferred<Record<string, unknown>>();
    vi.mocked(resetProjectPublicationTemplates).mockReturnValue(pending.promise);
    const { result } = renderHook(() => useProjectSettings('project-a'));
    await waitFor(() => expect(result.current.form.getFieldValue('publish_commit_message_template')).toBe('stored commit'));
    act(() => { void result.current.resetTemplates(); });
    await act(async () => { await i18n.changeLanguage('ru'); });
    expect(result.current.templateOperationPending).toBe(true);
    act(() => { void result.current.resetTemplates(); });
    expect(resetProjectPublicationTemplates).toHaveBeenCalledTimes(1);
    await act(async () => pending.resolve(response(defaults, true)));
    expect(result.current.defaultFlags.publish_commit_message_template).toBe(true);
    expect(message.success).toHaveBeenCalledWith(ru.projectSettings.templatesRestored);
  });

  it('does not start an old confirmation after navigating to another project', async () => {
    vi.mocked(loadProjectSettings).mockImplementation(async (id) => id === 'project-a' ? loaded() : loaded(defaults, true));
    const { result, rerender } = renderHook(({ id }) => useProjectSettings(id), { initialProps: { id: 'project-a' } });
    await waitFor(() => expect(result.current.form.getFieldValue('publish_commit_message_template')).toBe('stored commit'));
    const oldReset = result.current.resetTemplates;
    rerender({ id: 'project-b' });
    await waitFor(() => expect(result.current.form.getFieldValue('publish_commit_message_template')).toBe('default commit'));
    await act(async () => { await oldReset(); });
    expect(resetProjectPublicationTemplates).not.toHaveBeenCalled();
  });
});

it('defines the same reset keys and scope in Russian and English', () => {
  const keys = ['restoreAllTemplates', 'restoreAllTemplatesConfirm', 'restoreAllTemplatesDraftWarning', 'templatesRestored', 'failedRestoreTemplates'] as const;
  for (const key of keys) { expect(ru.projectSettings[key]).toBeTruthy(); expect(en.projectSettings[key]).toBeTruthy(); }
  expect(ru.projectSettings.takeoverSnapshotCommitTemplate).toBeTruthy();
  expect(en.projectSettings.templateVariablesTakeover).toBeTruthy();
  expect(ru.projectSettings.templateVariablesTakeover).toBeTruthy();
  expect(Object.keys(ru.projectSettings).sort()).toEqual(Object.keys(en.projectSettings).sort());
  expect(ru.projectSettings.restoreAllTemplatesConfirm).toContain('всех шести шаблонов');
  expect(en.projectSettings.restoreAllTemplatesConfirm).toContain('all six project templates');
});
