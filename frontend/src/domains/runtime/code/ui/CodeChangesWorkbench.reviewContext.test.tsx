import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { CodeChangesWorkbench } from './CodeChangesWorkbench';
import { createGateCodeDataSource } from '../api/gateCodeDataSource';
import { apiRequest } from '@shared/api/request';
import type { DiffViewerProps } from './DiffViewer';
import { selectionContext } from '../../gate/testing/commentFixtures';
vi.mock('@shared/api/request', async () => ({ ...await vi.importActual('@shared/api/request'), apiRequest: vi.fn() }));
vi.mock('./DiffViewer', () => ({ default: ({ revisionContext, onContextMenu, mode }: DiffViewerProps) => <button onClick={() => onContextMenu?.({ x: 1, y: 2,
  selectedText: 'old', range: selectionContext.range, selectionContext: revisionContext ? { ...revisionContext, diffSide: mode === 'file' ? 'HEAD' : 'BASE',
    selectedText: 'old', range: selectionContext.range } : undefined })}>Select {revisionContext?.repositoryAlias || 'missing'}</button> }));
beforeEach(() => {
  vi.mocked(apiRequest).mockReset();
  vi.mocked(apiRequest).mockImplementation(async (path) => {
    if (path.endsWith('/changes')) return { git_changes: [{ path: 'backend/src/a.ts', status: 'modified' }, { path: 'frontend/src/a.ts', status: 'modified' }] };
    const repository = path.includes('frontend%2F') ? 'frontend' : 'backend';
    return { repository_alias: repository, file_path: 'src/a.ts', base_sha: 'a'.repeat(40), head_sha: 'b'.repeat(40),
      original_content: repository === 'backend' ? 'old' : 'other', modified_content: 'new', patch: 'p', is_working_tree: true };
  });
});

it.each(['Source', 'Patch', 'Inline'])('opens a same-file discussion in Diff from %s without polling forcing it again', async (mode) => {
  const dataSource = createGateCodeDataSource('gate-1');
  const onVisibleDiffContext = vi.fn();
  const { rerender } = render(<CodeChangesWorkbench dataSource={dataSource} onVisibleDiffContext={onVisibleDiffContext} />);
  fireEvent.click(await screen.findByText('backend/src/a.ts'));
  await screen.findByRole('button', { name: 'Select backend' });
  fireEvent.click(screen.getByRole('radio', { name: mode }));
  const jumpTo = { ...selectionContext };
  rerender(<CodeChangesWorkbench dataSource={dataSource} onVisibleDiffContext={onVisibleDiffContext} jumpTo={jumpTo} />);
  await waitFor(() => expect(screen.getByRole('radio', { name: 'Diff' }).closest('label')).toHaveClass('ant-segmented-item-selected'), { timeout: 1000 });
  await waitFor(() => expect(onVisibleDiffContext.mock.calls.at(-1)?.[0]?.visibleSides).toEqual(['BASE', 'HEAD']), { timeout: 1000 });
  expect(screen.getByRole('radio', { name: mode === 'Inline' ? 'Inline' : 'Side by side' }).closest('label')).toHaveClass('ant-segmented-item-selected');
  fireEvent.click(screen.getByRole('radio', { name: 'Source' }));
  rerender(<CodeChangesWorkbench dataSource={dataSource} onVisibleDiffContext={onVisibleDiffContext} jumpTo={jumpTo} refreshKey={1} />);
  await waitFor(() => expect(onVisibleDiffContext.mock.calls.at(-1)?.[0]?.visibleSides).toEqual(['HEAD']));
  expect(screen.getByRole('radio', { name: 'Source' }).closest('label')).toHaveClass('ant-segmented-item-selected');
  rerender(<CodeChangesWorkbench dataSource={dataSource} onVisibleDiffContext={onVisibleDiffContext} jumpTo={{ ...jumpTo }} refreshKey={1} />);
  await waitFor(() => expect(screen.getByRole('radio', { name: 'Diff' }).closest('label')).toHaveClass('ant-segmented-item-selected'), { timeout: 1000 });
});

it('does not activate a cleared discussion request after the target finishes loading', async () => {
  let finish!: (value: unknown) => void;
  const pending = new Promise(resolve => { finish = resolve; });
  vi.mocked(apiRequest).mockImplementation(async path => path.endsWith('/changes')
    ? { git_changes: [{ path: 'backend/src/a.ts', status: 'modified' }] } : pending);
  const dataSource = createGateCodeDataSource('gate-2');
  const props = { dataSource, editMode: 'buffered' as const, actionPaths: ['backend/src/a.ts'] };
  const { rerender } = render(<CodeChangesWorkbench {...props} jumpTo={selectionContext} />);
  await screen.findByText('backend/src/a.ts');
  rerender(<CodeChangesWorkbench {...props} jumpTo={null} />);
  await act(async () => finish({ repository_alias: 'backend', file_path: 'src/a.ts',
    base_sha: 'a'.repeat(40), head_sha: 'b'.repeat(40), original_content: 'old', modified_content: 'new', patch: 'diff' }));
  await screen.findByRole('button', { name: 'Select backend' });
  expect(screen.getByRole('radio', { name: 'Source' }).closest('label')).toHaveClass('ant-segmented-item-selected');
});
describe('concrete diff metadata across the workbench', () => {
  it('keeps identical repository-relative paths separate and propagates current context and frozen selection', async () => {
    const contextMenu = vi.fn(); const onVisibleDiffContext = vi.fn();
    render(<CodeChangesWorkbench dataSource={createGateCodeDataSource('gate-1')} contextMenu={contextMenu}
      contextMenuLabel="Add review comment" onVisibleDiffContext={onVisibleDiffContext} />);
    fireEvent.click(await screen.findByText('backend/src/a.ts'));
    fireEvent.click(await screen.findByRole('button', { name: 'Select backend' }));
    fireEvent.click(screen.getByRole('button', { name: 'Add review comment' }));
    expect(contextMenu.mock.calls[0]?.[0].selectionContext).toEqual(selectionContext);
    expect(onVisibleDiffContext.mock.calls.at(-1)?.[0]).toMatchObject({ repositoryAlias: 'backend', filePath: 'src/a.ts', originalContent: 'old' });
    fireEvent.click(screen.getByText('frontend/src/a.ts'));
    await screen.findByRole('button', { name: 'Select frontend' });
    await waitFor(() => expect(onVisibleDiffContext.mock.calls.at(-1)?.[0]).toMatchObject({ repositoryAlias: 'frontend', filePath: 'src/a.ts', originalContent: 'other' }));
  });
  it('does not advertise a jump context when an unchanged diff displays its empty placeholder', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path) => path.endsWith('/changes')
      ? { git_changes: [{ path: 'backend/src/a.ts', status: 'modified' }] }
      : { repository_alias: 'backend', file_path: 'src/a.ts', base_sha: 'a'.repeat(40), head_sha: 'b'.repeat(40),
        original_content: 'old', modified_content: 'old', patch: '' });
    const onVisibleDiffContext = vi.fn();
    render(<CodeChangesWorkbench dataSource={createGateCodeDataSource('gate-1')} onVisibleDiffContext={onVisibleDiffContext} />);
    fireEvent.click(await screen.findByText('backend/src/a.ts'));
    await screen.findByRole('button', { name: 'Select backend' });
    expect(onVisibleDiffContext.mock.calls.at(-1)?.[0]).toBeNull();
  });

});

it('opens discussion file across repositories while file sidebar is collapsed', async () => {
  const dataSource = createGateCodeDataSource('gate-1');
  const { rerender } = render(<CodeChangesWorkbench dataSource={dataSource} />);
  fireEvent.click(await screen.findByText('backend/src/a.ts'));
  await screen.findByRole('button', { name: 'Select backend' });
  rerender(<CodeChangesWorkbench dataSource={dataSource} filesVisible={false} jumpTo={{ ...selectionContext, repositoryAlias: 'frontend' }} />);
  await screen.findByRole('button', { name: 'Select frontend' });
});

it('provides a full-width narrow file chooser that preserves the editor while choosing another file', async () => {
  const onFileOpened = vi.fn(); const dataSource = createGateCodeDataSource('gate-1');
  const { rerender } = render(<CodeChangesWorkbench dataSource={dataSource} filesOverlay onFileOpened={onFileOpened} />);
  const chooser = await screen.findByRole('region', { name: 'Files' });
  expect(chooser).toHaveStyle({ position: 'absolute', width: '100%' });
  fireEvent.click(await screen.findByText('frontend/src/a.ts'));
  await screen.findByRole('button', { name: 'Select frontend' });
  expect(onFileOpened).toHaveBeenCalledWith('frontend/src/a.ts');
  rerender(<CodeChangesWorkbench dataSource={dataSource} filesOverlay filesVisible={false} onFileOpened={onFileOpened} />);
  expect(screen.getByRole('button', { name: 'Select frontend' })).toBeInTheDocument();
});
