import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { CodeChangesWorkbench } from './CodeChangesWorkbench';
import type { CodeChange, CodeSelectionContext, DataSourceAdapter } from '../model/types';
vi.mock('@monaco-editor/react', () => ({ default: () => <div>Source viewer</div>, DiffEditor: () => <div>Diff viewer</div> }));
vi.mock('@shared/index', () => ({ useThemeMode: () => ({ isDark: false }), configureMonacoThemes: () => {}, getMonacoThemeName: () => 'vs' }));
const context: CodeSelectionContext = { repositoryAlias: 'backend', filePath: 'src/a.ts', baseSha: 'a', headSha: 'b', diffSide: 'HEAD', selectedText: 'new',
  range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4 } };
function source(changes: CodeChange[], repositories?: Array<{ alias: string; changes: CodeChange[] }>): DataSourceAdapter {
  return { fullTree: false, loadChanges: async () => ({ changes, repositories, files_changed: changes.length }), loadTree: async () => ({ nodes: [] }),
    loadDiff: async () => ({ original_content: 'old', modified_content: 'new', patch: 'p' }), loadFile: async () => ({ content: 'new' }) };
}
const filterName = /files with comments|gate.review.comments.filesWithComments/i;
describe('commented file presentation filter', () => {
  it('filters identical relative paths by repository in both flat files and repository groups', async () => {
    const backend = { path: 'src/a.ts', repo_alias: 'backend', repo_path: 'src/a.ts', status: 'modified' };
    const frontend = { path: 'src/a.ts', repo_alias: 'frontend', repo_path: 'src/a.ts', status: 'modified' };
    const ds = source([backend, frontend], [{ alias: 'backend', changes: [backend] }, { alias: 'frontend', changes: [frontend] }]);
    render(<CodeChangesWorkbench dataSource={ds} commentContexts={[context]} />);
    await screen.findByText('backend');
    fireEvent.click(screen.getByRole('checkbox', { name: filterName }));
    const files = screen.getByRole('region', { name: 'Files' });
    expect(within(files).getByText('backend')).toBeInTheDocument();
    expect(within(files).queryByText('frontend')).not.toBeInTheDocument();
    expect(within(files).getAllByTitle('src/a.ts')).toHaveLength(1);
  });
  it('keeps automatic viewed progress independent from the filtered file list, including discussion navigation', async () => {
    const ds = source([{ path: 'backend/src/a.ts', status: 'modified' }, { path: 'frontend/src/a.ts', status: 'modified' }]);
    const onViewedChange = vi.fn();
    const { rerender } = render(<CodeChangesWorkbench dataSource={ds} viewedTracking onViewedChange={onViewedChange} commentContexts={[context]} />);
    fireEvent.click(await screen.findByText('backend/src/a.ts'));
    fireEvent.click(screen.getByRole('checkbox', { name: filterName }));
    expect(screen.queryByText('frontend/src/a.ts')).not.toBeInTheDocument();
    rerender(<CodeChangesWorkbench dataSource={ds} viewedTracking onViewedChange={onViewedChange} commentContexts={[context]} jumpTo={{ ...context, repositoryAlias: 'frontend' }} />);
    await waitFor(() => expect(onViewedChange.mock.calls.at(-1)).toEqual([['backend/src/a.ts', 'frontend/src/a.ts'], 2]));
    expect(screen.getByRole('region', { name: 'Files' })).toBeVisible();
  });
  it('matches alternate metadata and exact workspace paths, excluding suffix collisions', async () => {
    const ds = source([{ path: 'one', repository_alias: 'backend', file_path: 'src/a.ts' },
      { path: 'two', repo_alias: 'frontend', repo_path: 'src/a.ts' }, { path: 'vendor/backend/src/a.ts' },
      { path: 'backend/src/a.ts.extra' }, { path: 'workspace', workspace_path: 'backend/src/a.ts' }]);
    render(<CodeChangesWorkbench dataSource={ds} commentContexts={[context]} />);
    await screen.findByText('one'); fireEvent.click(screen.getByRole('checkbox', { name: filterName }));
    expect(screen.getByText('one')).toBeInTheDocument(); expect(screen.getByText('workspace')).toBeInTheDocument();
    expect(screen.queryByText('two')).not.toBeInTheDocument(); expect(screen.queryByText('vendor/backend/src/a.ts')).not.toBeInTheDocument();
    expect(screen.queryByText('backend/src/a.ts.extra')).not.toBeInTheDocument();
  });
  it('keeps the files pane visible above a usable editor on narrow approval screens', async () => {
    const width = vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockReturnValue(390);
    const ds = source([{ path: 'backend/src/a.ts' }]);
    render(<CodeChangesWorkbench dataSource={ds} commentContexts={[context]} />);
    await screen.findByText('backend/src/a.ts');
    const files = screen.getByRole('region', { name: 'Files' });
    expect(files).toBeVisible(); expect(files).toHaveStyle({ width: '100%' });
    expect(files.parentElement).toHaveStyle({ flexDirection: 'column' });
    width.mockRestore();
  });
  it('shows no comment filter without the opt-in and handles empty comment contexts', async () => {
    const ds = source([{ path: 'backend/src/a.ts' }]);
    const { rerender } = render(<CodeChangesWorkbench dataSource={ds} />);
    await screen.findByText('backend/src/a.ts'); expect(screen.queryByRole('checkbox')).not.toBeInTheDocument();
    rerender(<CodeChangesWorkbench dataSource={ds} commentContexts={[]} />);
    fireEvent.click(screen.getByRole('checkbox', { name: filterName }));
    expect(screen.queryByText('backend/src/a.ts')).not.toBeInTheDocument();
  });
});
