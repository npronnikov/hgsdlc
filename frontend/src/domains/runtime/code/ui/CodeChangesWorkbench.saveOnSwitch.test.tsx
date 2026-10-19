import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor, act, within } from '@testing-library/react';
import { PermissionModalProvider } from '@shared/rbac/PermissionModal';
import { MemoryRouter } from 'react-router-dom';
import { RequirePermission } from '@shared/rbac/guards';
import { CodeChangesWorkbench } from './CodeChangesWorkbench';
import type { DataSourceAdapter } from '../model/types';
import { selectionContext } from '../../gate/testing/commentFixtures';

vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({
    value,
    onChange,
  }: {
    value?: string;
    onChange?: (v: string) => void;
  }) => (
    <textarea
      data-testid="editor"
      value={value ?? ''}
      onChange={(e) => onChange && onChange(e.target.value)}
    />
  ),
  DiffEditor: () => <div data-testid="diff-editor" />,
}));

vi.mock('@shared/index', () => ({
  useThemeMode: () => ({ isDark: false }),
  configureMonacoThemes: () => {},
  getMonacoThemeName: () => 'vs',
}));

function makeDs(): DataSourceAdapter {
  return {
    fullTree: false,
    loadChanges: vi.fn().mockResolvedValue({
      changes: [
        { path: 'a.js', status: 'modified' },
        { path: 'b.js', status: 'modified' },
      ],
      files_changed: 2,
      diff_base: 'HEAD',
    }),
    loadDiff: vi.fn().mockResolvedValue({ patch: '', original_content: 'x', modified_content: 'x' }),
    loadFile: vi.fn().mockResolvedValue({ content: 'x', hash: 'H1', language: 'javascript' }),
    saveFile: vi.fn().mockResolvedValue({ hash: 'H2' }),
  } as DataSourceAdapter;
}

const auth = vi.hoisted(() => ({ token: 'session', user: { username: 'alice', roles: [], permissions: { run_list: true } as Record<string, boolean> }, refreshUser: vi.fn() }));
vi.mock('@shared/auth/AuthContext', () => ({ useAuth: () => auth }));

async function editAndSwitch() {
  fireEvent.click(await screen.findByText('a.js'));
  fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
  fireEvent.change(await screen.findByTestId('editor'), { target: { value: 'EDITED' } });
  fireEvent.click(await screen.findByText('b.js'));
}

describe('CodeChangesWorkbench save-on-switch (direct-save)', () => {
  beforeEach(() => { auth.user.permissions = { run_list: true }; });
  it('accepts a discussion jump only after saving and preserves the draft after cancel or save failure', async () => {
    const ds = makeDs();
    vi.mocked(ds.loadDiff).mockImplementation(async () => ({ patch: 'diff', original_content: 'old', modified_content: 'new',
      repository_alias: 'backend', file_path: 'b.js', base_sha: 'a'.repeat(40), head_sha: 'b'.repeat(40) }));
    vi.mocked(ds.loadFile).mockResolvedValue({ content: 'new', hash: 'H1' });
    const { rerender } = render(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} />, { wrapper: PermissionModalProvider });
    fireEvent.click(await screen.findByText('a.js'));
    fireEvent.click(await screen.findByRole('radio', { name: 'Source' }));
    fireEvent.change(await screen.findByTestId('editor'), { target: { value: 'EDITED' } });
    const jumpTo = { ...selectionContext, filePath: 'b.js' };
    rerender(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} jumpTo={jumpTo} />);
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(screen.getByTestId('editor')).toHaveValue('EDITED');
    expect(ds.loadDiff).not.toHaveBeenCalledWith('b.js');
    vi.mocked(ds.saveFile!).mockRejectedValueOnce(new Error('save unavailable'));
    rerender(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} jumpTo={{ ...jumpTo }} />);
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Save' }));
    await screen.findByText(/save unavailable/);
    expect(screen.getByTestId('editor')).toHaveValue('EDITED');
    expect(ds.loadDiff).not.toHaveBeenCalledWith('b.js');
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('b.js'));
    await waitFor(() => expect(screen.getByRole('radio', { name: 'Diff' }).closest('label')).toHaveClass('ant-segmented-item-selected'));
  });
  it('opens a confirmation with the current dirty file', async () => {
    render(<CodeChangesWorkbench dataSource={makeDs()} editMode="direct-save" showFullTree={false} />, { wrapper: PermissionModalProvider });
    await editAndSwitch();
    expect(await screen.findByRole('dialog')).toHaveTextContent('a.js');
  });
  it('switches without a confirmation in buffered mode', async () => {
    const ds = makeDs();
    render(<CodeChangesWorkbench dataSource={ds} editMode="buffered" showFullTree={false} />, { wrapper: PermissionModalProvider });
    await editAndSwitch();
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('b.js'));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });
  it('cancel preserves the draft without opening the target file', async () => {
    const ds = makeDs();
    render(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} />, { wrapper: PermissionModalProvider });
    await editAndSwitch();
    fireEvent.click(await screen.findByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(screen.getByTestId('editor')).toHaveValue('EDITED');
    expect(ds.loadDiff).not.toHaveBeenCalledWith('b.js');
    expect(ds.saveFile).not.toHaveBeenCalled();
  });
  it('save persists the dirty file before opening the selected target', async () => {
    const ds = makeDs();
    render(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} />, { wrapper: PermissionModalProvider });
    await editAndSwitch();
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(ds.saveFile).toHaveBeenCalledWith('a.js', expect.objectContaining({ content: 'EDITED' })));
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('b.js'));
  });
  it('discard opens the target without saving', async () => {
    const ds = makeDs();
    render(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} />, { wrapper: PermissionModalProvider });
    await editAndSwitch();
    fireEvent.click(await screen.findByRole('button', { name: /discard edits/i }));
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('b.js'));
    expect(ds.saveFile).not.toHaveBeenCalled();
  });
  it('save failure keeps the draft and confirmation open', async () => {
    const ds = makeDs();
    vi.mocked(ds.saveFile!).mockRejectedValueOnce(new Error('conflict: stale'));
    render(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} />, { wrapper: PermissionModalProvider });
    await editAndSwitch();
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(ds.saveFile).toHaveBeenCalledWith('a.js', expect.objectContaining({ content: 'EDITED' })));
    expect(screen.getByTestId('editor')).toHaveValue('EDITED');
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(ds.loadDiff).not.toHaveBeenCalledWith('b.js');
  });
  it('hides an open switch confirmation on denial and blocks save and discard until restored', async () => {
    const ds = makeDs();
    const View = () => <MemoryRouter><RequirePermission permission="run_list"><CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} /></RequirePermission></MemoryRouter>;
    const { rerender } = render(<View />);
    await editAndSwitch();
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(dialog).toBeVisible());
    const save = within(dialog).getByRole('button', { name: 'Save' });
    const discard = within(dialog).getByRole('button', { name: /discard edits/i });
    auth.user.permissions = {};
    rerender(<View />);
    expect(dialog).not.toBeVisible();
    fireEvent.click(save);
    fireEvent.click(discard);
    await act(async () => {});
    expect(ds.saveFile).not.toHaveBeenCalled();
    expect(ds.loadDiff).not.toHaveBeenCalledWith('b.js');
    auth.user.permissions = { run_list: true };
    rerender(<View />);
    expect(screen.getByTestId('editor')).toHaveValue('EDITED');
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(ds.saveFile).toHaveBeenCalledWith('a.js', expect.objectContaining({ content: 'EDITED' })));
  });
});
