import { describe, it, expect } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import CodeFileTree from './CodeFileTree';
import type { CodeTreeData, DataSourceAdapter } from '../model/types';

function makeDataSource(nodes: CodeTreeData['nodes']): DataSourceAdapter {
  return {
    fullTree: true,
    loadChanges: () => Promise.resolve({}),
    loadDiff: () => Promise.resolve({}),
    loadFile: () => Promise.resolve({}),
    loadTree: () => Promise.resolve({ workspace_ready: true, nodes }),
  } as DataSourceAdapter;
}

describe('CodeFileTree', () => {
  it('рисует artifact-бейдж на produced-узлах и не рисует на прочих', async () => {
    const dataSource = makeDataSource([
      { name: 'Sample.java', path: 'src/demo/Sample.java', kind: 'file', produced: true },
      { name: 'other.md', path: 'docs/other.md', kind: 'file', produced: false },
    ]);
    render(<CodeFileTree dataSource={dataSource} onSelectFile={() => {}} />);

    const artifactRow = (await screen.findByText('Sample.java')).closest('.code-tree-node-title');
    expect(artifactRow).not.toBeNull();
    expect(within(artifactRow as HTMLElement).getByText(/artifact/i)).toBeInTheDocument();

    const plainRow = screen.getByText('other.md').closest('.code-tree-node-title');
    expect(plainRow).not.toBeNull();
    expect(within(plainRow as HTMLElement).queryByText(/artifact/i)).toBeNull();
  });

  it('рендерит .hgsdlc записи без клиентской фильтрации', async () => {
    const dataSource = makeDataSource([
      { name: '.hgsdlc', path: '.hgsdlc', kind: 'dir', produced: false },
    ]);
    render(<CodeFileTree dataSource={dataSource} onSelectFile={() => {}} />);
    expect(await screen.findByText('.hgsdlc')).toBeInTheDocument();
  });
});
