import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent, within } from '@testing-library/react';
import ChangedFilesList from './ChangedFilesList';
import type { CodeChange, CodeRepositoryGroup } from '../model/types';

const changes: CodeChange[] = [
  { path: 'a.js', status: 'modified' },
  { path: 'b.js', status: 'modified' },
];

describe('ChangedFilesList', () => {
  it('зовёт onSelect с путём файла по клику', () => {
    const onSelect = vi.fn();
    render(<ChangedFilesList changes={changes} selectedPath={null} onSelect={onSelect} />);
    fireEvent.click(screen.getByText('a.js'));
    expect(onSelect).toHaveBeenCalledWith('a.js');
  });

  it('для repository groups показывает repo_path, но выбирает workspace path', () => {
    const onSelect = vi.fn();
    render(
      <ChangedFilesList
        changes={[
          {
            path: 'front/app/page.tsx',
            repo_path: 'app/page.tsx',
            status: 'modified',
            repo_alias: 'front',
          },
        ]}
        repositoryGroups={
          [
            {
              alias: 'front',
              changes: [
                {
                  path: 'front/app/page.tsx',
                  repo_path: 'app/page.tsx',
                  status: 'modified',
                  repo_alias: 'front',
                },
              ],
            },
          ] as CodeRepositoryGroup[]
        }
        selectedPath={null}
        onSelect={onSelect}
      />,
    );
    fireEvent.click(screen.getByText('app/page.tsx'));
    expect(onSelect).toHaveBeenCalledWith('front/app/page.tsx');
  });

  it('показывает бейдж несохранённых правок только для файлов из dirtyPaths', () => {
    render(
      <ChangedFilesList
        changes={changes}
        selectedPath={null}
        onSelect={() => {}}
        dirtyPaths={new Set(['a.js'])}
      />,
    );
    const rowA = screen.getByText('a.js').closest('button');
    const rowB = screen.getByText('b.js').closest('button');
    expect(rowA).not.toBeNull();
    expect(rowB).not.toBeNull();
    expect(within(rowA as HTMLElement).queryByTestId('dirty-badge')).toBeInTheDocument();
    expect(within(rowB as HTMLElement).queryByTestId('dirty-badge')).toBeNull();
  });

  it('без dirtyPaths бейджей нет (обратная совместимость)', () => {
    render(<ChangedFilesList changes={changes} selectedPath={null} onSelect={() => {}} />);
    expect(screen.queryByTestId('dirty-badge')).toBeNull();
  });

  it('подсвечивает файлы из actionPaths (маркер «ожидает действия») только у нужных', () => {
    render(
      <ChangedFilesList
        changes={changes}
        selectedPath={null}
        onSelect={() => {}}
        actionPaths={new Set(['a.js'])}
      />,
    );
    const rowA = screen.getByText('a.js').closest('button');
    const rowB = screen.getByText('b.js').closest('button');
    expect(rowA).not.toBeNull();
    expect(rowB).not.toBeNull();
    expect(within(rowA as HTMLElement).queryByTestId('action-badge')).toBeInTheDocument();
    expect(within(rowB as HTMLElement).queryByTestId('action-badge')).toBeNull();
  });

  it('без actionPaths маркеров действия нет (обратная совместимость)', () => {
    render(<ChangedFilesList changes={changes} selectedPath={null} onSelect={() => {}} />);
    expect(screen.queryByTestId('action-badge')).toBeNull();
  });

  it('рисует artifact-бейдж на produced-записях и не рисует на прочих', () => {
    render(
      <ChangedFilesList
        changes={[
          { path: 'src/demo/Sample.java', status: 'modified', produced: true },
          { path: 'docs/other.md', status: 'modified', produced: false },
        ]}
        selectedPath={null}
        onSelect={() => {}}
      />,
    );
    const artifactRow = screen.getByText('src/demo/Sample.java').closest('button');
    expect(artifactRow).not.toBeNull();
    expect(within(artifactRow as HTMLElement).getByText(/artifact/i)).toBeInTheDocument();
    const plainRow = screen.getByText('docs/other.md').closest('button');
    expect(plainRow).not.toBeNull();
    expect(within(plainRow as HTMLElement).queryByText(/artifact/i)).toBeNull();
  });
});
